"""Layer A, protocol: lifecycle, discovery, resources and prompts through the official MCP SDK."""
from __future__ import annotations

import json

import pytest
from mcp.shared.exceptions import McpError
from mcp.types import AnyUrl

from bench.client import raw_post, rest_get

pytestmark = pytest.mark.protocol

EXPECTED_TOOLS = {
    "annotate_mutations_byProteinChange", "annotate_mutations_byGenomicChange", "annotate_mutations_byHGVSg",
    "annotate_mutations_byHGVSc", "annotate_copyNumberAlterations", "annotate_structuralVariants",
    "annotate_germline_mutations_byGenomicChange", "annotate_germline_mutations_byHGVSg",
    "annotate_germline_mutations_byHGVSc", "info", "levels", "levels_sensitive", "levels_resistance",
    "levels_prognostic", "levels_diagnostic", "utils_cancerGeneList", "utils_allCuratedGenes",
    "get_guide",
}
REQUIRED_ARGS = {
    "annotate_mutations_byGenomicChange": {"genomicLocation"},
    "annotate_mutations_byHGVSg": {"hgvsg"},
    "annotate_mutations_byHGVSc": {"hgvsc"},
    "annotate_copyNumberAlterations": {"copyNameAlterationType"},
    "annotate_structuralVariants": {"structuralVariantType"},
    "annotate_germline_mutations_byGenomicChange": {"genomicLocation"},
    "annotate_germline_mutations_byHGVSg": {"hgvsg"},
    "annotate_germline_mutations_byHGVSc": {"hgvsc"},
    "get_guide": {"name"},
}
EXPECTED_RESOURCES = {
    "oncokb://info": "application/json",
    "oncokb://levels": "application/json",
    "oncokb://levels/sensitive": "application/json",
    "oncokb://levels/resistance": "application/json",
    "oncokb://levels/prognostic": "application/json",
    "oncokb://levels/diagnostic": "application/json",
    "oncokb://cancer-gene-list": "application/json",
    "oncokb://guides/index": "text/markdown",
    "oncokb://guides/overview": "text/markdown",
    "oncokb://guides/evidence-levels": "text/markdown",
    "oncokb://guides/tumor-types": "text/markdown",
    "oncokb://guides/pitfalls": "text/markdown",
}


def test_initialize_negotiates_2025_11_25(sdk, record):
    init = sdk.init_result
    record["protocolVersion"] = init.protocolVersion
    assert init.protocolVersion == "2025-11-25"
    assert init.serverInfo.name == "oncokb"
    assert init.serverInfo.title == "OncoKB"
    assert init.serverInfo.version
    caps = init.capabilities
    assert caps.tools is not None and caps.tools.listChanged is False
    assert caps.resources is not None and caps.resources.subscribe is False
    assert caps.prompts is not None
    assert "get_guide" in (init.instructions or "")
    assert "oncokb://guides/overview" in init.instructions
    assert "https://www.oncokb.org/terms" in init.instructions


def test_ping(sdk, record):
    sdk.run("ping", lambda s: s.send_ping())


def test_tools_list_contract(tools, record):
    record["tool_count"] = len(tools)
    assert set(tools) == EXPECTED_TOOLS
    for name, tool in tools.items():
        schema = tool.inputSchema
        assert schema.get("type") == "object", name
        assert isinstance(schema.get("properties", {}), dict), name
        assert tool.annotations is not None and tool.annotations.readOnlyHint is True, name
        assert tool.description, name
        assert set(schema.get("required", [])) == REQUIRED_ARGS.get(name, set()), name


def test_tool_schema_enums(tools, record):
    cna = tools["annotate_copyNumberAlterations"].inputSchema["properties"]["copyNameAlterationType"]
    assert {"AMPLIFICATION", "DELETION", "GAIN", "LOSS"} <= set(cna["enum"])
    sv = tools["annotate_structuralVariants"].inputSchema["properties"]["structuralVariantType"]
    assert "FUSION" in sv["enum"]
    ref = tools["annotate_mutations_byProteinChange"].inputSchema["properties"]["referenceGenome"]
    assert ref.get("default") == "GRCh37"


def test_resources_list(sdk, record):
    listed = sdk.run("resources/list", lambda s: s.list_resources())
    got = {str(r.uri): r.mimeType for r in listed.resources}
    assert got == EXPECTED_RESOURCES
    templates = sdk.run("resources/templates/list", lambda s: s.list_resource_templates())
    assert templates.resourceTemplates == []


@pytest.mark.parametrize("uri", sorted(EXPECTED_RESOURCES))
def test_resource_read(sdk, record, uri):
    result = sdk.run("resources/read", lambda s: s.read_resource(AnyUrl(uri)))
    assert len(result.contents) == 1
    content = result.contents[0]
    assert str(content.uri) == uri
    assert content.mimeType == EXPECTED_RESOURCES[uri]
    assert content.text.strip()
    record["bytes"] = len(content.text.encode())
    if content.mimeType == "application/json":
        json.loads(content.text)
    else:
        assert content.text.lstrip().startswith("#"), "guide should be markdown with a heading"


def test_resource_info_is_demo_release(sdk, record):
    result = sdk.run("resources/read", lambda s: s.read_resource(AnyUrl("oncokb://info")))
    info = json.loads(result.contents[0].text)
    assert info["dataVersion"]["version"] == "v7.1"


def test_guides_index_links_every_guide(sdk, record):
    text = sdk.run("resources/read", lambda s: s.read_resource(AnyUrl("oncokb://guides/index"))).contents[0].text
    for uri in EXPECTED_RESOURCES:
        if uri.startswith("oncokb://guides/") and uri != "oncokb://guides/index":
            assert uri in text, uri


def test_guide_overview_mentions_tools(sdk, tools, record):
    text = sdk.run("resources/read", lambda s: s.read_resource(AnyUrl("oncokb://guides/overview"))).contents[0].text
    assert "annotate_mutations_byProteinChange" in text
    mentioned = {name for name in tools if name in text}
    record["tools_mentioned_in_overview"] = len(mentioned)
    assert len(mentioned) >= 5


GUIDE_NAMES = sorted(uri.removeprefix("oncokb://guides/") for uri in EXPECTED_RESOURCES if uri.startswith("oncokb://guides/"))


def test_get_guide_offers_exactly_the_guide_resources(tools, record):
    assert sorted(tools["get_guide"].inputSchema["properties"]["name"]["enum"]) == GUIDE_NAMES


@pytest.mark.parametrize("name", GUIDE_NAMES)
def test_get_guide_returns_the_resource_text(sdk, record, name):
    result = sdk.call_tool("get_guide", {"name": name})
    assert result.isError is False
    # Text only: a client that shows the model structuredContent instead of text would hide the guide.
    assert result.structuredContent is None
    assert len(result.content) == 1 and result.content[0].type == "text"
    resource = sdk.run("resources/read", lambda s: s.read_resource(AnyUrl(f"oncokb://guides/{name}")))
    assert result.content[0].text == resource.contents[0].text


def test_get_guide_unknown_name_is_tool_error(sdk, record):
    result = sdk.call_tool("get_guide", {"name": "nope"})
    assert result.isError is True
    assert "Unknown guide 'nope'" in result.content[0].text and "overview" in result.content[0].text


def test_unknown_resource_is_jsonrpc_error(sdk, record):
    with pytest.raises(McpError) as err:
        sdk.run("resources/read", lambda s: s.read_resource(AnyUrl("oncokb://nope")))
    assert err.value.error.code == -32002


def test_prompts_list(sdk, record):
    listed = sdk.run("prompts/list", lambda s: s.list_prompts())
    prompts = {p.name: p for p in listed.prompts}
    assert set(prompts) == {"oncokb_overview", "annotate_alteration"}
    args = {a.name: a.required for a in prompts["annotate_alteration"].arguments}
    assert args == {"question": True}
    assert prompts["oncokb_overview"].arguments == []


def test_prompt_get_annotate_alteration(sdk, record):
    question = "Is BRAF V600E oncogenic in melanoma?"
    result = sdk.run("prompts/get", lambda s: s.get_prompt("annotate_alteration", {"question": question}))
    assert len(result.messages) == 1
    message = result.messages[0]
    assert message.role == "user"
    assert question in message.content.text
    assert "oncokb://guides/overview" in message.content.text
    assert "https://faq.oncokb.org/licensing" in message.content.text


def test_prompt_get_overview(sdk, record):
    result = sdk.run("prompts/get", lambda s: s.get_prompt("oncokb_overview"))
    assert "tools/list" in result.messages[0].content.text


def test_prompt_missing_required_argument(sdk, record):
    with pytest.raises(McpError) as err:
        sdk.run("prompts/get", lambda s: s.get_prompt("annotate_alteration", {}))
    assert err.value.error.code == -32602


def test_unknown_tool_is_protocol_error(sdk, record):
    with pytest.raises(McpError) as err:
        sdk.run("tools/call", lambda s: s.call_tool("no_such_tool", {}))
    assert err.value.error.code == -32602


def test_bad_tool_argument_is_tool_error(sdk, record):
    result = sdk.call_tool("annotate_copyNumberAlterations", {"hugoSymbol": "BRAF", "copyNameAlterationType": "BOGUS"})
    assert result.isError is True
    assert result.content and result.content[0].text


def test_missing_required_argument_is_tool_error(sdk, record):
    result = sdk.call_tool("annotate_mutations_byGenomicChange", {})
    assert result.isError is True


@pytest.mark.parametrize("tool,args", [
    ("annotate_mutations_byProteinChange", {"hugoSymbol": 5, "alteration": "V600E"}),
    ("annotate_mutations_byProteinChange", {"hugoSymbol": "BRAF", "alteration": "V600E", "tumorType": True}),
    ("annotate_mutations_byProteinChange", {"hugoSymbol": "BRAF", "alteration": ["V600E"]}),
    ("annotate_mutations_byProteinChange", {"hugoSymbol": "BRAF", "alteration": "V600E", "detail": {"x": 1}}),
    ("annotate_copyNumberAlterations", {"hugoSymbol": "BRAF", "copyNameAlterationType": 1}),
    ("utils_allCuratedGenes", {"hugoSymbol": 673}),
    ("utils_cancerGeneList", {"version": 4.25}),
    ("get_guide", {"name": 1}),
])
def test_non_string_value_for_a_string_argument_is_tool_error(sdk, record, tool, args):
    result = sdk.call_tool(tool, args)
    assert result.isError is True
    assert "must be a string, not" in result.content[0].text


def test_null_means_not_given_and_numbers_still_work(sdk, record):
    nulls = {"hugoSymbol": None, "tumorType": None, "detail": None, "treatmentLimit": None, "consequence": None}
    with_nulls = sdk.call_tool("annotate_mutations_byProteinChange", {"entrezGeneId": 673, "alteration": "V600E", **nulls})
    without = sdk.call_tool("annotate_mutations_byProteinChange", {"entrezGeneId": "673", "alteration": "V600E"})
    assert with_nulls.isError is False and without.isError is False
    assert with_nulls.structuredContent == without.structuredContent
    assert sdk.call_tool("utils_cancerGeneList", {"version": None, "limit": 1}).isError is False
    missing = sdk.call_tool("annotate_mutations_byHGVSg", {"hgvsg": None})
    assert missing.isError is True and "Missing required argument 'hgvsg'" in missing.content[0].text


def test_compact_text_is_safe_without_structured_content(sdk, record):
    # What a client that drops structuredContent shows the model.
    text = sdk.call_tool("annotate_mutations_byProteinChange",
                         {"hugoSymbol": "ROS1", "alteration": "G2032R", "tumorType": "NSCLC"}).content[0].text
    assert "3 therapeutic evidence rows (1 sensitivity, 2 resistance)" in text
    assert "resistance: not a recommended treatment" in text
    assert "diagnostic and" in text and "prognostic evidence rows" in text
    assert "structuredContent" in text
    text = sdk.call_tool("annotate_mutations_byProteinChange",
                         {"hugoSymbol": "BRAF", "alteration": "V600E", "detail": "full"}).content[0].text
    assert "30 therapeutic evidence rows, only the first 13 returned" in text
    assert "no tumor type given" in text and "cut to fit the size limit" in text
    assert "Only the returned portion is in structuredContent" in text and "complete result" not in text
    assert "For more therapeutic rows, use detail=compact with treatmentLimit=50 or pass a tumor type." in text


def test_text_names_treatment_limit_as_the_cause(sdk, record):
    text = sdk.call_tool("annotate_mutations_byProteinChange",
                         {"hugoSymbol": "BRAF", "alteration": "V600E"}).content[0].text
    assert "5 returned, highest level first (limited by treatmentLimit; raise it for more)" in text
    assert "size limit" not in text and "complete result" not in text


@pytest.mark.parametrize("detail", ["compact", "full"])
@pytest.mark.parametrize("bad", ["\n", "\u202e"])
def test_caller_text_is_sanitized_in_the_summary_only(sdk, record, bad, detail):
    # The text replaces control and format characters; structuredContent holds the value as data.
    name = f"AAA-BBB-{bad}CCC Fusion"
    result = sdk.call_tool("annotate_mutations_byProteinChange", {"hugoSymbol": "BRAF", "alteration": name, "detail": detail})
    assert bad not in result.content[0].text and "AAA-BBB-?CCC Fusion" in result.content[0].text
    assert result.structuredContent["query"]["alteration"] == name


@pytest.mark.parametrize("detail", ["compact", "full"])
@pytest.mark.parametrize("alteration", ["A600E", "AAA-BBB-CCC Fusion", "D211N"])
def test_text_says_no_entry_only_for_valid_input(sdk, base_url, record, alteration, detail):
    # Whether A600E has an error depends on the server's transcript service (none in this stack), so
    # the expectation follows REST. The fusion name always has one, and D211N never does.
    args = {"hugoSymbol": "BRAF", "alteration": alteration}
    rest, _ = rest_get(base_url, "/api/v1/annotate/mutations/byProteinChange", args, f"errors.{alteration}")
    if alteration != "A600E":
        assert bool(rest["errors"]) == ("Fusion" in alteration)
    text = sdk.call_tool("annotate_mutations_byProteinChange", {**args, "detail": detail}).content[0].text
    if rest["errors"]:
        assert text.startswith("INVALID INPUT: " + rest["errors"][0]["message"])
        assert "no OncoKB entry" not in text
    else:
        assert "INVALID INPUT" not in text and "no OncoKB entry for this exact variant" in text


def test_object_results_use_structured_content(sdk, record):
    result = sdk.call_tool("info", {})
    assert result.isError is False
    assert result.structuredContent is not None
    assert result.structuredContent["dataVersion"]["version"] == "v7.1"
    # The text block is a short pointer, not a second copy of the payload.
    assert "structuredContent" in result.content[0].text
    assert len(result.content[0].text) < 2000


def test_list_results_are_structured_pages_with_text_summary(sdk, record):
    # Gene lists are paged objects in structuredContent; the single text content is a short prose
    # summary that points at structuredContent, not a second copy of the data.
    result = sdk.call_tool("utils_allCuratedGenes", {"includeEvidence": False})
    assert result.isError is False
    assert isinstance(result.structuredContent, dict)
    assert isinstance(result.structuredContent.get("genes"), list)
    assert len(result.content) == 1 and result.content[0].type == "text"
    assert "structuredContent" in result.content[0].text
    assert not result.content[0].text.lstrip().startswith(("[", "{"))


def test_capped_result_fits_result_limit(mcp_url, record):
    # The default mcp.max_result_bytes is 32 KB for the whole tools/call result (structuredContent,
    # text and envelope). A full BRAF V600E answer is ~59 KB, so it must come back cut, within it.
    r = raw_post(mcp_url, {"jsonrpc": "2.0", "id": 7, "method": "tools/call",
                           "params": {"name": "annotate_mutations_byProteinChange",
                                      "arguments": {"hugoSymbol": "BRAF", "alteration": "V600E", "detail": "full"}}},
                 headers={"MCP-Protocol-Version": "2025-11-25"}, name="tools/call")
    assert r.status_code == 200
    result = r.json()["result"]
    assert result["structuredContent"]["truncation"]["truncated"] is True
    assert len(json.dumps(result, ensure_ascii=False, separators=(",", ":")).encode("utf-8")) <= 32 * 1024
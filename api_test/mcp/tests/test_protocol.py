"""Layer A, protocol: lifecycle, discovery, resources and prompts through the official MCP SDK."""
from __future__ import annotations

import json

import pytest
from mcp.shared.exceptions import McpError
from mcp.types import AnyUrl

from bench.client import raw_post

pytestmark = pytest.mark.protocol

EXPECTED_TOOLS = {
    "annotate_mutations_byProteinChange", "annotate_mutations_byGenomicChange", "annotate_mutations_byHGVSg",
    "annotate_mutations_byHGVSc", "annotate_copyNumberAlterations", "annotate_structuralVariants",
    "annotate_germline_mutations_byGenomicChange", "annotate_germline_mutations_byHGVSg",
    "annotate_germline_mutations_byHGVSc", "info", "levels", "levels_sensitive", "levels_resistance",
    "levels_prognostic", "levels_diagnostic", "utils_cancerGeneList", "utils_allCuratedGenes",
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
    assert "oncokb://guides/overview" in (init.instructions or "")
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
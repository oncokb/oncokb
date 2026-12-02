"""Layer A, gold: field-level facts from the v7.1 demo dump, checked through MCP tools/call."""
from __future__ import annotations

import pytest

from _runner import run_assertions
from conftest import case_params


@pytest.mark.parametrize("case", case_params("gold"))
def test_gold(case, sdk, tools, record):
    run_assertions(case, sdk, tools, record)

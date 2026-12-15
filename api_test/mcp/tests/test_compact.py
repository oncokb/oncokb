"""Compact responses, paging and the result size cap (from PR #4285)."""
from __future__ import annotations

import pytest

from _runner import run_assertions
from conftest import case_params


@pytest.mark.parametrize("case", case_params("compact"))
def test_compact(case, sdk, tools, record):
    run_assertions(case, sdk, tools, record)

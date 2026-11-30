"""Compact responses, paging and size cap (PR #4285). Each case names the tool arguments it needs
in requires_args and is skipped when the server does not advertise them."""
from __future__ import annotations

import pytest

from _runner import run_assertions
from conftest import case_params


@pytest.mark.parametrize("case", case_params("compact"))
def test_compact(case, sdk, tools, record):
    run_assertions(case, sdk, tools, record)

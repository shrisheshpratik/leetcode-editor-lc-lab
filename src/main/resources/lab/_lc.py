"""
_lc.py - local LeetCode run/debug harness for PyCharm
=====================================================

Why this exists
---------------
The LeetCode Editor plugin only *runs* and *submits* code on LeetCode's
servers. It ships no debugger, so PyCharm breakpoints inside your solution
never hit. This gives you a real local loop:

    right-click the problem file  ->  Debug '<problem name>'

What it does
------------
* injects ListNode / TreeNode / Optional / List ... so LeetCode snippets
  (which assume the judge pre-defines those names) import cleanly
* parses the ``Input:`` / ``Output:`` examples from the problem header
* also loads your own cases from ``<problem>.cases.json`` next to the file
* calls your ``Solution`` with real arguments and compares results
* prints PASS / FAIL per case, full traceback when something raises

Command line / PyCharm "Parameters"
-----------------------------------
    --list               list every case with its number, run nothing
    --case N             run only case N  (put it in the run configuration
                         and the debugger stops on exactly that input)
    --examples-only      skip your custom cases
    --custom-only        skip the problem's own examples
    --init-cases         create <problem>.cases.json from the examples
    --no-fail-exit       always exit 0 (handy with "stop on exception off")
    --json               emit one JSON report instead of the console text
                         (used by lcui.py, the local dashboard)

Custom cases file
-----------------
``[1]Two Sum.cases.json`` next to the problem:

    {
      "cases": [
        {"name": "empty input", "args": {"nums": [], "target": 0}, "expected": []},
        {"args": [ [3,3], 6 ], "expected": [0,1]},
        {"name": "just print the result", "args": {"nums": [1,2], "target": 3}}
      ]
    }

``args`` is either a dict by parameter name or a list in signature order.
Omit ``expected`` to run the case without asserting (debug only).
"""

from __future__ import annotations

import ast
import contextlib
import copy
import importlib.util
import inspect
import io
import json
import math
import os
import re
import sys
import time
import traceback
import typing
from html.parser import HTMLParser


# --------------------------------------------------------------------------
# LeetCode's pre-defined node types
# --------------------------------------------------------------------------
class ListNode:
    def __init__(self, val=0, next=None):
        self.val = val
        self.next = next

    def __repr__(self):
        return f"ListNode({self.val})"


class TreeNode:
    def __init__(self, val=0, left=None, right=None):
        self.val = val
        self.left = left
        self.right = right

    def __repr__(self):
        return f"TreeNode({self.val})"


class Node:
    """Generic graph / n-ary node (neighbors, random, parent, child...)."""

    def __init__(self, val=0, **kwargs):
        self.val = val
        self.next = kwargs.get("next")
        self.left = kwargs.get("left")
        self.right = kwargs.get("right")
        self.random = kwargs.get("random")
        self.parent = kwargs.get("parent")
        self.child = kwargs.get("child")
        self.prev = kwargs.get("prev")
        self.neighbors = kwargs.get("neighbors", [])

    def __repr__(self):
        return f"Node({self.val})"


_TYPING_NAMES = {
    "Optional": typing.Optional,
    "List": typing.List,
    "Dict": typing.Dict,
    "Set": typing.Set,
    "Tuple": typing.Tuple,
    "Deque": typing.Deque,
    "DefaultDict": typing.DefaultDict,
    "Any": typing.Any,
    "Union": typing.Union,
}


# --------------------------------------------------------------------------
# Parsing the examples out of the header comments
# --------------------------------------------------------------------------
_REGION_RE = re.compile(r"leetcode submit region begin")
_SECTION_RE = re.compile(r"^#\s*@lc code=start", re.I)
_INVISIBLE = dict.fromkeys(
    map(ord, "\u200b\u200c\u200d\u2060\ufeff\u200e\u200f\u00ad"), None
)
_INVISIBLE[0x00A0] = " "
_BLOCK_TAGS = {
    "p", "div", "pre", "li", "tr", "table", "ul", "ol", "h1", "h2", "h3",
    "h4", "h5", "h6", "section", "article", "blockquote", "hr", "dt", "dd", "dl",
}


def _clean_text(text: str) -> str:
    """Normalise invisible characters that sometimes ride along in descriptions."""
    return text.translate(_INVISIBLE)


class _HTMLText(HTMLParser):
    """HTML -> text lines: block boundaries become newlines, <pre> is kept."""

    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.parts: list[str] = []
        self.pre = 0
        self.skip = 0

    def handle_starttag(self, tag, attrs):
        if tag in ("script", "style"):
            self.skip += 1
        elif tag == "pre":
            self.pre += 1
            self.parts.append("\n")
        elif tag == "br":
            self.parts.append("\n")
        elif tag in _BLOCK_TAGS:
            self.parts.append("\n")

    def handle_startendtag(self, tag, attrs):
        if tag == "br" or tag in _BLOCK_TAGS:
            self.parts.append("\n")

    def handle_endtag(self, tag):
        if tag in ("script", "style"):
            self.skip = max(0, self.skip - 1)
        elif tag == "pre":
            self.pre = max(0, self.pre - 1)
            self.parts.append("\n")
        elif tag in _BLOCK_TAGS:
            self.parts.append("\n")

    def handle_data(self, data):
        if self.skip:
            return
        if self.pre:
            self.parts.append(data.replace("\r\n", "\n").replace("\r", "\n"))
        else:
            self.parts.append(re.sub(r"\s+", " ", data))


_HTML_MARKUP_RE = re.compile(
    r"</?(?:p|pre|div|ul|ol|li|h[1-6]|table|tr|td|th|blockquote|strong|em|code|span|br|sup|sub)(?:\s[^<>]*)?/?>"
)


def _looks_like_html(text: str) -> bool:
    """Only raw-HTML headers (HTML content mode), not prose mentioning tags.

    Plain description text legitimately contains '<' comparisons and sample
    markup like '<DIV>' or '<TAG>', so require real lowercase HTML markup
    with closing block tags.
    """
    if "&nbsp;" in text and re.search(r"</(?:p|div|pre|li|td|h[1-6])>", text):
        return True
    tags = _HTML_MARKUP_RE.findall(text)
    if len(tags) < 3:
        return False
    return re.search(r"</(?:p|div|pre|ul|ol|li|h[1-6]|table|blockquote)>", text) is not None


def _html_to_lines(text: str) -> list[str]:
    parser = _HTMLText()
    parser.feed(text)
    parser.close()
    joined = _clean_text("".join(parser.parts))
    lines: list[str] = []
    for raw in joined.splitlines():
        line = raw.strip()
        if line:
            lines.append(line)
    return lines


def _strip_comment_marker(raw: str) -> str:
    """Remove the leading '#' and exactly one space the editor wrote.

    Trailing spaces are kept: the 80-column wrapper breaks lines after a
    space, and joining wrapped lines with "" must restore that space.
    """
    line = raw.rstrip("\r\n")
    indent = len(line) - len(line.lstrip())
    if indent < len(line) and line[indent] == "#":
        body = line[indent + 1:]
        if body.startswith(" "):
            body = body[1:]
        return body
    return line


def _comment_lines(source: str) -> list[str]:
    """Description lines at the top of the file (also see _header_lines)."""
    return _header_lines(source)


def _header_lines(source: str) -> list[str]:
    """Plain-text lines of the problem description at the top of the file.

    Handles the default ``# `` comment block, docstring headers (multiline
    comment mode) and raw-HTML headers (HTML content mode).
    """
    lines = source.splitlines()
    bodies: list[str] = []
    seen = False
    i = 0
    while i < len(lines):
        raw = lines[i]
        stripped = raw.strip()
        if _REGION_RE.search(stripped) or stripped.startswith("# @lc code=start"):
            break
        if not seen and (
            stripped == ""
            or stripped.startswith("#!")
            or re.match(r"^from\s+__future__\s+import\b", stripped)
            or re.match(r"^#.*coding[:=]", stripped)
        ):
            i += 1
            continue
        if stripped.startswith("#"):
            bodies.append(_strip_comment_marker(raw))
            seen = True
            i += 1
            continue
        if not seen and ('"""' in stripped or "'''" in stripped):
            quote = '"""' if '"""' in stripped else "'''"
            head, _, tail = stripped.partition(quote)
            if not head.strip() and quote in tail:
                # single-line docstring: """text"""
                bodies.append(tail.split(quote, 1)[0])
                i += 1
            else:
                if tail:
                    bodies.append(tail)
                i += 1
                while i < len(lines):
                    chunk = lines[i]
                    if quote in chunk:
                        before = chunk.split(quote, 1)[0]
                        if before:
                            bodies.append(before)
                        i += 1
                        break
                    bodies.append(chunk)
                    i += 1
            seen = True
            continue
        break

    text = "\n".join(bodies)
    if _looks_like_html(text):
        return _html_to_lines(text)
    return [_clean_text(line) for line in bodies]


def split_top_level(text: str) -> list[str]:
    """Split on commas that are not inside quotes/brackets."""
    parts, buf, depth, quote, esc = [], [], 0, None, False
    for ch in text:
        if quote:
            buf.append(ch)
            if esc:
                esc = False
            elif ch == "\\":
                esc = True
            elif ch == quote:
                quote = None
        else:
            if ch in "\"'":
                quote = ch
                buf.append(ch)
            elif ch in "[{(":
                depth += 1
                buf.append(ch)
            elif ch in "]})":
                depth -= 1
                buf.append(ch)
            elif ch == "," and depth == 0:
                parts.append("".join(buf))
                buf = []
            else:
                buf.append(ch)
    if buf:
        parts.append("".join(buf))
    return [p.strip() for p in parts if p.strip()]


def _replace_hash_placeholders(text: str) -> str:
    """Standalone '#' inside a literal (tree level separators) -> "#" string."""
    out: list[str] = []
    quote = None
    esc = False
    i, n = 0, len(text)
    while i < n:
        ch = text[i]
        if quote:
            out.append(ch)
            if esc:
                esc = False
            elif ch == "\\":
                esc = True
            elif ch == quote:
                quote = None
            i += 1
            continue
        if ch in "\"'":
            quote = ch
            out.append(ch)
            i += 1
            continue
        if ch == "#":
            prev = text[i - 1] if i > 0 else ""
            j = i + 1
            while j < n and text[j] in " \t":
                j += 1
            nxt = text[j] if j < n else ""
            if prev in "[, \t" or prev == "":
                if nxt in ",] \t" or nxt == "":
                    out.append('"#"')
                    i += 1
                    continue
        out.append(ch)
        i += 1
    return "".join(out)


def parse_value(text: str):
    """Turn a LeetCode literal ('true', '[1,2]', '<quoted>', 3) into Python."""
    t = _clean_text(text).strip()
    if not t:
        return t
    try:
        return json.loads(t)
    except Exception:
        pass
    if "#" in t:
        try:
            return json.loads(_replace_hash_placeholders(t))
        except Exception:
            pass
    try:
        return ast.literal_eval(t)
    except Exception:
        pass
    low = t.lower()
    if low in ("inf", "+inf", "infinity"):
        return math.inf
    if low in ("-inf", "-infinity"):
        return -math.inf
    if low == "nan":
        return math.nan
    if t.endswith(".") and t[:-1].strip():
        try:
            return parse_value(t[:-1])
        except Exception:
            pass
    return t


def _balanced(text: str) -> bool:
    """True when every bracket/quote in text is closed."""
    depth, quote, esc = 0, None, False
    for ch in text:
        if quote:
            if esc:
                esc = False
            elif ch == "\\":
                esc = True
            elif ch == quote:
                quote = None
        else:
            if ch in "\"'":
                quote = ch
            elif ch in "[{(":
                depth += 1
            elif ch in "]})":
                depth = max(0, depth - 1)
    return depth == 0 and quote is None


def _scan_string_end(text: str, start: int) -> int:
    quote = text[start]
    i, n = start + 1, len(text)
    while i < n:
        ch = text[i]
        if ch == "\\":
            i += 2
            continue
        if ch == quote:
            return i + 1
        i += 1
    return n


def _take_literal_chunk(text: str, start: int) -> tuple[str, int]:
    """Take one bracket group / string / scalar from text starting at start."""
    n = len(text)
    ch = text[start]
    if ch in "[{(":
        depth = 0
        i = start
        quote = None
        esc = False
        while i < n:
            c = text[i]
            if quote:
                if esc:
                    esc = False
                elif c == "\\":
                    esc = True
                elif c == quote:
                    quote = None
            elif c in "\"'":
                quote = c
            elif c in "[{(":
                depth += 1
            elif c in "]})":
                depth -= 1
                if depth == 0:
                    return text[start:i + 1], i + 1
            i += 1
        return text[start:], n
    if ch in "\"'":
        end = _scan_string_end(text, start)
        return text[start:end], end
    i = start
    while i < n and text[i] not in ", \t\r\n[{\"'":
        i += 1
    if i == start:
        i = start + 1
    return text[start:i], i


def parse_sequence(text: str) -> list:
    """Parse one or more literal values written back to back.

    Design problems put two arrays on separate lines
    (``["LRUCache", ...]`` then ``[[2], [1, 1], ...]``) and positional
    function problems write ``[1,2,3], 4``; both become a list of values.
    JSON is tried first, then Python literals (single-quoted arrays).
    """
    text = _clean_text(text).strip()
    values: list = []
    index, size = 0, len(text)
    decoder = json.JSONDecoder()
    while index < size:
        while index < size and text[index] in " \t\r\n,":
            index += 1
        if index >= size:
            break
        try:
            value, end = decoder.raw_decode(text, index)
            values.append(value)
            index = end
            continue
        except Exception:
            pass
        chunk, end = _take_literal_chunk(text, index)
        if end <= index:
            break
        values.append(parse_value(chunk))
        index = end
    return values


def _strip_explanation(text: str) -> str:
    return re.split(r"\s*(?:Explanation|解释)\s*[:：]", text, maxsplit=1, flags=re.I)[0].strip()


def _scan_assignments(text: str) -> list[tuple[int, int, str]]:
    """(name_start, value_start, name) for every top-level ``name =`` chunk.

    Works for comma-separated arguments (``nums = [1,2], k = 2``) and for
    arguments written on separate lines without commas.
    """
    found: list[tuple[int, int, str]] = []
    i, n = 0, len(text)
    quote = None
    esc = False
    depth = 0
    while i < n:
        ch = text[i]
        if quote:
            if esc:
                esc = False
            elif ch == "\\":
                esc = True
            elif ch == quote:
                quote = None
            i += 1
            continue
        if ch in "\"'":
            quote = ch
            i += 1
            continue
        if ch in "[{(":
            depth += 1
            i += 1
            continue
        if ch in "]})":
            depth = max(0, depth - 1)
            i += 1
            continue
        if depth == 0 and (ch.isalpha() or ch == "_"):
            j = i + 1
            while j < n and (text[j].isalnum() or text[j] == "_"):
                j += 1
            k = j
            while k < n and text[k] in " \t\r\n":
                k += 1
            if k < n and text[k] == "=" and (k + 1 >= n or text[k + 1] != "="):
                found.append((i, k + 1, text[i:j]))
                i = k + 1
                continue
            i = j
            continue
        i += 1
    return found


def _commit_input(pending: dict, body: str) -> None:
    text = _clean_text(body).strip()
    if not text:
        return
    pending["raw"] = text
    assigns = _scan_assignments(text)
    if assigns:
        first = text[:assigns[0][0]].strip(" \t\r\n,")
        named: dict = {}
        for idx, (_start, value_start, name) in enumerate(assigns):
            end = assigns[idx + 1][0] if idx + 1 < len(assigns) else len(text)
            raw_value = text[value_start:end].strip(" \t\r\n,").strip()
            named[name] = parse_value(raw_value)
        if first:
            values = parse_sequence(first)
            if values:
                pending["inputs"]["_positional"] = values
        pending["inputs"].update(named)
        return
    values = parse_sequence(text)
    if len(values) == 1:
        pending["inputs"]["_positional"] = [values[0]]
    else:
        pending["inputs"]["_positional"] = values


_HEADING_RE = re.compile(r"^(?:Example|示例)\s*(\d+)?\s*[:：]?\s*$", re.I)
_INPUT_LABEL_RE = re.compile(r"^(?:Input|输入)\s*[:：]\s*(.*)$|^(?:Input|输入)\s*$")
_OUTPUT_LABEL_RE = re.compile(r"^(?:Output|输出)\s*[:：]\s*(.*)$|^(?:Output|输出)\s*$")
_INPUT_PLAIN_RE = re.compile(r"^(?:Input|输入)\s+(.+)$")
_OUTPUT_PLAIN_RE = re.compile(r"^(?:Output|输出)\s+(.+)$")
_STOP_RE = re.compile(
    r"^(?:Explanation|解释|Note|注意|Constraints|提示|Follow\s*-?\s*up|Followup)\b", re.I
)
# Labels that can appear inline (collapsed descriptions / HTML).
_LABEL_TOKEN_RE = re.compile(
    r"(?<![A-Za-z0-9_])(?:"
    r"(?:Example|示例)\s*\d+\s*[:：]?"
    r"|(?:Explanation|解释|Constraints|提示|Note|注意)\s*[:：]?"
    r"|(?:(?-i:Input)|输入)\s*[:：]"
    r"|(?:(?-i:Output)|输出)\s*[:：]"
    r")(?![A-Za-z0-9_])"
)


def _quote_mask(line: str) -> list[bool]:
    mask = [False] * len(line)
    quote = None
    esc = False
    for i, ch in enumerate(line):
        if quote:
            mask[i] = True
            if esc:
                esc = False
            elif ch == "\\":
                esc = True
            elif ch == quote:
                quote = None
            continue
        if ch == '"':
            quote = '"'
            mask[i] = True
        elif ch == "'" and (i == 0 or not line[i - 1].isalnum()):
            quote = "'"
            mask[i] = True
    return mask


def _split_label_line(line: str) -> list[str]:
    """Split a collapsed line carrying several labels into one piece each."""
    mask = _quote_mask(line)
    positions = [m.start() for m in _LABEL_TOKEN_RE.finditer(line) if not mask[m.start()]]
    if len(positions) < 2:
        return [line]
    pieces: list[str] = []
    for idx, pos in enumerate(positions):
        end = positions[idx + 1] if idx + 1 < len(positions) else len(line)
        piece = line[pos:end].lstrip()
        if piece.strip():
            pieces.append(piece)
    return pieces or [line]


def _input_label(line: str) -> str | None:
    m = _INPUT_LABEL_RE.match(line)
    if m:
        return m.group(1) or ""
    m = _INPUT_PLAIN_RE.match(line)
    if m:
        rest = m.group(1)
        if rest.startswith(("[", "{", '"', "'", "-")) or re.match(r"^\d", rest) or "=" in rest:
            return rest
    return None


def _output_label(line: str) -> str | None:
    m = _OUTPUT_LABEL_RE.match(line)
    if m:
        return m.group(1) or ""
    m = _OUTPUT_PLAIN_RE.match(line)
    if m:
        rest = m.group(1)
        if rest.startswith(("[", "{", '"', "'", "-")) or re.match(r"^\d", rest) or rest.lower() in (
            "true", "false", "null", "none",
        ):
            return rest
    return None


def _quote_open(text: str) -> bool:
    """True when text ends inside an unterminated quoted literal."""
    quote = None
    esc = False
    for ch in text:
        if quote:
            if esc:
                esc = False
            elif ch == "\\":
                esc = True
            elif ch == quote:
                quote = None
        elif ch in "\"'":
            quote = ch
    return quote is not None


def _join_fragments(parts: list[str]) -> str:
    """Rejoin a wrapped header value split across comment lines.

    CommentUtils breaks lines longer than 80 columns at a punctuation char,
    keeping the space before the break, so plain glue restores wrapped text.
    But a literal ``\\n`` inside a quoted example value is turned into a real
    line break by the editor (e.g. ``"dir\\n\\tsubdir1"``). A break inside
    an open string on a short line (< 45 chars after the label prefix) is such a literal newline and
    comes back as the escape sequence so the value stays valid JSON.
    """
    if not parts:
        return ""
    text = parts[0]
    seglen = len(text)
    for nxt in parts[1:]:
        if _quote_open(text) and seglen < 45:
            text += "\\n" + nxt
            seglen = len(nxt)
        else:
            text += nxt
            seglen += len(nxt)
    return text


def parse_examples(source: str) -> list[dict]:
    """Return [{'label','inputs','expected','has_expected'}, ...].

    Handles the layouts LeetCode Editor writes into the header:

    * function problems - ``Input: s = "ab#c", t = "ad#c"`` on one line;
    * design problems  - ``Input`` then ``["LRUCache", "put", ...]`` and
      ``[[2], [1, 1], ...]`` on following lines;
    * wrapped lines (the plugin breaks text at 80 columns) and collapsed
      lines carrying Input and Output on the same line;
    * raw-HTML and docstring headers when those editor options are on;
    * Chinese labels (输入 / 输出) from leetcode.cn.
    """
    lines: list[str] = []
    for line in _header_lines(source):
        lines.extend(_split_label_line(line))

    cases: list[dict] = []
    pending: dict | None = None
    parts: list[str] = []
    mode: str | None = None
    label_number: int | None = None

    def finalize(parse_output: bool = True) -> None:
        nonlocal pending, parts, mode
        if pending is None:
            return
        if mode == "input":
            _commit_input(pending, _join_fragments(parts))
        elif mode == "output" and parse_output:
            text = _strip_explanation(_clean_text(_join_fragments(parts)).strip())
            if text:
                pending["expected"] = parse_value(text)
                pending["has_expected"] = True
        cases.append(pending)
        pending = None
        parts = []
        mode = None

    for raw_line in lines:
        text = raw_line.strip()
        if not text:
            continue

        heading = _HEADING_RE.match(text)
        if heading:
            if pending is not None:
                finalize(parse_output=(mode == "output"))
            label_number = int(heading.group(1)) if heading.group(1) else None
            continue

        lead_trimmed = raw_line.lstrip()
        inp = _input_label(lead_trimmed)
        if inp is not None:
            if pending is not None:
                finalize(parse_output=(mode == "output"))
            pending = {
                "raw": "",
                "inputs": {},
                "expected": None,
                "has_expected": False,
                "example": label_number,
            }
            parts = [inp]
            mode = "input"
            continue

        out = _output_label(lead_trimmed)
        if out is not None:
            if pending is None:
                continue
            if mode == "input":
                _commit_input(pending, _join_fragments(parts))
            mode = "output"
            parts = [out]
            joined = _join_fragments(parts).strip()
            if joined and _balanced(joined):
                finalize(parse_output=True)
            continue

        if _STOP_RE.match(text):
            if pending is not None:
                finalize(parse_output=(mode == "output"))
            continue

        if mode == "input":
            parts.append(raw_line)
        elif mode == "output":
            parts.append(raw_line)
            joined = _join_fragments(parts).strip()
            if joined and _balanced(joined):
                finalize(parse_output=True)

    if pending is not None:
        finalize(parse_output=(mode == "output"))

    for index, case in enumerate(cases, 1):
        case["label"] = f"example {case.get('example') or index}"
        case["source"] = "example"
    return cases


def design_class_name(examples: list[dict]) -> str | None:
    """Name of the class a design problem instantiates (ops[0])."""
    for case in examples:
        positional = case["inputs"].get("_positional")
        if (
            isinstance(positional, list)
            and len(positional) >= 2
            and isinstance(positional[0], list)
            and positional[0]
            and all(isinstance(op, str) for op in positional[0])
            and isinstance(positional[1], list)
        ):
            return positional[0][0]
    return None


# --------------------------------------------------------------------------
# Custom cases
# --------------------------------------------------------------------------
def cases_path(problem_path: str) -> str:
    stem, _ = os.path.splitext(problem_path)
    return stem + ".cases.json"


def load_custom_cases(problem_path: str, warnings: list[str] | None = None,
                      override: str | None = None) -> list[dict]:
    def note(message: str) -> None:
        if warnings is None:
            print(message)
        else:
            warnings.append(message)

    path = override or cases_path(problem_path)
    if not os.path.exists(path):
        return []
    try:
        with open(path, encoding="utf-8-sig") as fh:
            data = json.load(fh)
    except (OSError, json.JSONDecodeError) as exc:
        note(f"  ! could not read {os.path.basename(path)}: {exc}")
        return []

    raw = data.get("cases", data) if isinstance(data, dict) else data
    if not isinstance(raw, list):
        note(f"  ! {os.path.basename(path)} must hold a list of cases")
        return []

    cases = []
    for index, item in enumerate(raw):
        if not isinstance(item, dict) or "args" not in item:
            note(f"  ! custom case {index + 1} skipped (needs an \"args\" key)")
            continue
        args = item["args"]
        if isinstance(args, dict):
            inputs = dict(args)
        elif isinstance(args, list):
            inputs = {"_positional": list(args)}
        else:
            note(f"  ! custom case {index + 1} skipped (args must be object or array)")
            continue
        cases.append(
            {
                "inputs": inputs,
                "expected": item.get("expected"),
                "has_expected": "expected" in item,
                "label": item.get("name") or f"custom {index + 1}",
                "source": "custom",
                "custom_index": index,
            }
        )
    return cases


def init_cases_file(problem_path: str, examples: list[dict], override: str | None = None) -> str:
    path = override or cases_path(problem_path)
    if os.path.exists(path):
        return f"already exists: {os.path.basename(path)}"
    payload = {
        "cases": [
            {
                "name": case["label"],
                "args": {k: v for k, v in case["inputs"].items() if k != "_positional"}
                or case["inputs"].get("_positional", []),
                **({"expected": case["expected"]} if case["has_expected"] else {}),
            }
            for case in examples
        ]
    }
    with open(path, "w", encoding="utf-8") as fh:
        json.dump(payload, fh, indent=2)
        fh.write("\n")
    return f"created {os.path.basename(path)}"


# --------------------------------------------------------------------------
# Building / reading LeetCode structures
# --------------------------------------------------------------------------
def build_linked(values):
    head = None
    for v in reversed(values or []):
        head = ListNode(v, head)
    return head


def build_tree(values):
    if not values:
        return None
    it = iter(values)
    root = TreeNode(next(it))
    queue = [root]
    while queue:
        node = queue.pop(0)
        try:
            v = next(it)
        except StopIteration:
            break
        if v is not None:
            node.left = TreeNode(v)
            queue.append(node.left)
        try:
            v = next(it)
        except StopIteration:
            break
        if v is not None:
            node.right = TreeNode(v)
            queue.append(node.right)
    return root


def linked_to_list(node):
    out, seen = [], set()
    while node is not None and id(node) not in seen:
        seen.add(id(node))
        out.append(node.val)
        node = getattr(node, "next", None)
    return out


def tree_to_list(root):
    if root is None:
        return []
    out, queue = [], [root]
    while queue:
        node = queue.pop(0)
        if node is None:
            out.append(None)
            continue
        out.append(node.val)
        queue.append(node.left)
        queue.append(node.right)
    while out and out[-1] is None:
        out.pop()
    return out


def _annotation_text(fn) -> str:
    try:
        return " ".join(str(v) for v in fn.__annotations__.values())
    except Exception:
        return ""


def _param_annotations(fn, params: list[str]) -> list[str]:
    """One annotation string per parameter, so ListNode/TreeNode conversion
    only touches the argument that actually holds a node."""
    try:
        sig = inspect.signature(fn)
    except (TypeError, ValueError):
        return ["" for _ in params]
    out = []
    for name in params:
        param = sig.parameters.get(name)
        if param is None or param.annotation is inspect.Parameter.empty:
            out.append("")
        else:
            out.append(str(param.annotation))
    return out


def convert_arg(value, annotation: str):
    name = str(annotation)
    if isinstance(value, list):
        if "ListNode" in name:
            return build_linked(value)
        if "TreeNode" in name:
            return build_tree(value)
    return value


def normalise(value):
    if isinstance(value, ListNode):
        return linked_to_list(value)
    if isinstance(value, TreeNode):
        return tree_to_list(value)
    if isinstance(value, float):
        return round(value, 9)
    if isinstance(value, (list, tuple)):
        return [normalise(v) for v in value]
    return value


def _canonical_list(value: list):
    """Order-independent form, so "in any order" problems compare fairly."""
    canon = [_canonical_list(item) if isinstance(item, list) else item for item in value]
    try:
        return sorted(canon, key=lambda item: repr(item))
    except Exception:
        return canon


def equal(got, expected, unordered: bool = False) -> bool:
    got, expected = normalise(got), normalise(expected)
    if (got is None and expected == []) or (expected is None and got == []):
        return True
    if unordered and isinstance(got, list) and isinstance(expected, list):
        if _canonical_list(got) == _canonical_list(expected):
            return True
    if isinstance(got, float) and isinstance(expected, (int, float)):
        return math.isclose(got, float(expected), rel_tol=1e-5, abs_tol=1e-5)
    if isinstance(expected, float) and isinstance(got, (int, float)):
        return math.isclose(expected, float(got), rel_tol=1e-5, abs_tol=1e-5)
    if isinstance(got, list) and isinstance(expected, list) and len(got) == len(expected):
        if any(isinstance(g, float) or isinstance(e, float) for g, e in zip(got, expected)):
            try:
                return all(
                    math.isclose(float(g), float(e), rel_tol=1e-5, abs_tol=1e-5)
                    for g, e in zip(got, expected)
                )
            except (TypeError, ValueError):
                pass
    return got == expected


# --------------------------------------------------------------------------
# Runner
# --------------------------------------------------------------------------
def ensure_runtime(namespace: dict) -> None:
    for name, obj in _TYPING_NAMES.items():
        namespace.setdefault(name, obj)
    namespace.setdefault("ListNode", ListNode)
    namespace.setdefault("TreeNode", TreeNode)
    namespace.setdefault("Node", Node)
    import collections

    namespace.setdefault("deque", collections.deque)
    namespace.setdefault("defaultdict", collections.defaultdict)
    namespace.setdefault("Counter", collections.Counter)
    namespace.setdefault("OrderedDict", collections.OrderedDict)


def _load_module(path: str):
    name = "_lc_problem_" + re.sub(r"\W+", "_", os.path.basename(path))
    sys.path.insert(0, os.path.dirname(os.path.abspath(path)))
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    # LeetCode snippets assume ListNode / Optional / List ... already exist.
    # Inject them *before* the module body runs so annotations resolve even
    # when the file has no `from __future__ import annotations`.
    ensure_runtime(module.__dict__)
    spec.loader.exec_module(module)
    return module


def _find_solution(namespace: dict):
    if "Solution" in namespace:
        return namespace["Solution"]
    for value in namespace.values():
        if isinstance(value, type) and value.__name__ == "Solution":
            return value
    return None


def _pick_method(solution, cases, preferred: str | None = None):
    """Pick the method the examples are meant for.

    LeetCode files usually hold just the one template method, but solutions
    grow helpers. Name overlap with the example inputs is the strongest
    signal, positional examples fall back to the argument count, and the
    name the AST read from the file breaks ties.
    """
    methods = {}
    for name in dir(solution):
        if name.startswith("_"):
            continue
        try:
            value = getattr(solution, name)
        except Exception:
            continue
        if callable(value):
            methods[name] = value
    if not methods:
        return None, []

    wanted_names = set()
    wanted_count = None
    if cases:
        first = cases[0]["inputs"]
        names = set(first.keys()) - {"_positional"}
        if names:
            wanted_names = names
        else:
            positional = first.get("_positional") or []
            wanted_count = len(positional)

    scored = []
    for name, fn in methods.items():
        try:
            params = [p for p in inspect.signature(fn).parameters if p != "self"]
        except (TypeError, ValueError):
            params = []
        score = 0
        if wanted_names:
            score += 3 * len(wanted_names & set(params))
            score -= len(set(params) - wanted_names)
        if wanted_count is not None:
            score -= 2 * abs(len(params) - wanted_count)
        if preferred and name == preferred:
            score += 2
        scored.append((score, -len(params), name, fn, params))
    scored.sort(key=lambda item: (item[0], item[1]), reverse=True)
    _, _, _, fn, params = scored[0]
    return fn, params


def _design_args(inputs: dict):
    """(operations, arguments) for a design case, or (None, None)."""
    if isinstance(inputs, dict) and "operations" in inputs and "arguments" in inputs:
        ops = inputs.get("operations")
        args = inputs.get("arguments")
        if isinstance(ops, list) and isinstance(args, list):
            return list(ops), list(args)
        return None, None
    if isinstance(inputs, dict):
        positional = inputs.get("_positional")
        if isinstance(positional, list) and len(positional) == 2:
            ops, args = positional
            if isinstance(ops, list) and isinstance(args, list):
                return list(ops), list(args)
    return None, None


def _design_hint(cases) -> str | None:
    for case in cases:
        ops, args = _design_args(case["inputs"])
        if not ops or not args:
            continue
        if len(ops) != len(args):
            continue
        if all(isinstance(op, str) and re.fullmatch(r"[A-Za-z_]\w*", op) for op in ops):
            return ops[0]
    return None


def _find_design_class(namespace: dict, hint: str):
    value = namespace.get(hint)
    if isinstance(value, type):
        return value
    for item in namespace.values():
        if isinstance(item, type) and item.__name__ == hint:
            return item
    return None


def _design_entry(case: dict, produced, error, capture, duration_ms: float) -> dict:
    return {
        "number": case["number"],
        "source": case["source"],
        "label": case["label"],
        "inputs": jsonable(case["inputs"]),
        "positional": True,
        "expected": jsonable(case["expected"]),
        "expectedDisplay": repr(case["expected"]),
        "hasExpected": bool(case["has_expected"]),
        "got": jsonable(None if error else produced),
        "gotDisplay": repr(None if error else produced),
        "passed": None,
        "error": error,
        "stdout": capture.getvalue(),
        "customIndex": case.get("custom_index"),
        "durationMs": round(duration_ms, 3),
    }


def _run_design(cls, cases, report: dict) -> dict:
    """Run an operations-style design question (LRUCache, MinStack, ...)."""
    report["method"] = cls.__name__
    report["design"] = True
    report["params"] = ["operations", "arguments"]
    report["paramsDetail"] = [
        {"name": "operations", "type": "str[]", "hasDefault": False},
        {"name": "arguments", "type": "any[][]", "hasDefault": False},
    ]
    report["signature"] = f"{cls.__name__}(operations, arguments)"

    results = []
    run_started = time.perf_counter()
    for case in cases:
        ops, arguments = _design_args(case["inputs"])
        shown_case = dict(case)
        shown_case["inputs"] = copy.deepcopy(case["inputs"])
        capture = io.StringIO()
        produced = []
        error = None
        started = time.perf_counter()
        if not ops or arguments is None or len(ops) != len(arguments):
            error = (
                "A design case needs two equally long lists: the operations\n"
                "and the arguments used for each call."
            )
        else:
            try:
                with contextlib.redirect_stdout(capture):
                    first = arguments[0] if isinstance(arguments[0], list) else []
                    instance = cls(*first)
                    produced.append(None)
                    for name, call_args in zip(ops[1:], arguments[1:]):
                        if not isinstance(call_args, list):
                            call_args = [call_args]
                        method = getattr(instance, name)
                        produced.append(normalise(method(*call_args)))
            except Exception:
                error = traceback.format_exc()
        duration_ms = (time.perf_counter() - started) * 1000

        entry = _design_entry(shown_case, produced, error, capture, duration_ms)
        if error:
            if case["has_expected"]:
                report["checked"] += 1
            report["errors"] += 1
        elif case["has_expected"]:
            report["checked"] += 1
            entry["passed"] = equal(produced, case["expected"], report.get("unordered", False))
            if entry["passed"]:
                report["passed"] += 1
        results.append(entry)

    report["cases"] = results
    report["durationMs"] = round((time.perf_counter() - run_started) * 1000, 3)
    report["ok"] = report["passed"] == report["checked"] and report["errors"] == 0
    return report


def _case_key(case: dict) -> str:
    def norm(value):
        if isinstance(value, dict):
            return {k: norm(v) for k, v in sorted(value.items())}
        if isinstance(value, (list, tuple)):
            return [norm(v) for v in value]
        return value

    try:
        return json.dumps(
            [norm(case["inputs"]), normalise(case["expected"]), case["has_expected"]],
            sort_keys=True,
            default=str,
        )
    except Exception:
        return repr(case)


def _format_inputs(inputs: dict) -> str:
    parts = []
    for name, value in inputs.items():
        if name == "_positional":
            continue
        text = repr(value)
        if len(text) > 70:
            text = text[:67] + "..."
        parts.append(f"{name}={text}")
    if not parts:
        for value in inputs.get("_positional", []):
            text = repr(value)
            if len(text) > 70:
                text = text[:67] + "..."
            parts.append(text)
    return "  ".join(parts)


def _parse_cli(argv: list[str]) -> dict:
    opts = {
        "case": None,
        "list": False,
        "init": False,
        "examples_only": False,
        "custom_only": False,
        "fail_exit": True,
        "json": False,
        "cases": None,
    }
    i = 0
    while i < len(argv):
        arg = argv[i]
        if arg == "--case" and i + 1 < len(argv):
            try:
                opts["case"] = int(argv[i + 1])
            except ValueError:
                print(f"  --case needs a number, got {argv[i + 1]!r}")
            i += 2
            continue
        if arg == "--cases" and i + 1 < len(argv):
            opts["cases"] = argv[i + 1]
            i += 2
            continue
        if arg.startswith("--cases="):
            opts["cases"] = arg.split("=", 1)[1]
        elif arg.startswith("--case="):
            try:
                opts["case"] = int(arg.split("=", 1)[1])
            except ValueError:
                print(f"  --case needs a number, got {arg!r}")
        elif arg == "--list":
            opts["list"] = True
        elif arg == "--init-cases":
            opts["init"] = True
        elif arg == "--examples-only":
            opts["examples_only"] = True
        elif arg == "--custom-only":
            opts["custom_only"] = True
        elif arg == "--no-fail-exit":
            opts["fail_exit"] = False
        elif arg == "--json":
            opts["json"] = True
        i += 1
    return opts


# --------------------------------------------------------------------------
# Structured report (used by lcui.py, the local dashboard)
# --------------------------------------------------------------------------
def jsonable(value):
    """Make a value safe for json.dump: no Infinity/NaN, no custom objects."""
    if value is None or isinstance(value, (str, bool, int)):
        return value
    if isinstance(value, float):
        if math.isnan(value) or math.isinf(value):
            return repr(value)
        return value
    if isinstance(value, dict):
        return {str(k): jsonable(v) for k, v in value.items()}
    if isinstance(value, (list, tuple, set)):
        return [jsonable(v) for v in value]
    return repr(value)


def _annotation_label(annotation) -> str:
    if isinstance(annotation, str):
        return annotation
    return getattr(annotation, "__name__", str(annotation))


def _signature_text(fn) -> str:
    try:
        sig = inspect.signature(fn)
    except (TypeError, ValueError):
        return "()"
    parts = []
    for param in sig.parameters.values():
        if param.name == "self":
            continue
        text = param.name
        if param.annotation is not inspect.Parameter.empty:
            text += f": {_annotation_label(param.annotation)}"
        if param.default is not inspect.Parameter.empty:
            text += " = " + repr(param.default)
        parts.append(text)
    ret = ""
    if sig.return_annotation is not inspect.Signature.empty:
        ret = " -> " + _annotation_label(sig.return_annotation)
    return f"({', '.join(parts)}){ret}"


def _case_summary(case: dict) -> dict:
    return {
        "number": case["number"],
        "source": case["source"],
        "label": case["label"],
        "inputs": jsonable(case["inputs"]),
        "positional": "_positional" in case["inputs"],
        "expected": jsonable(case["expected"]),
        "hasExpected": case["has_expected"],
        "customIndex": case.get("custom_index"),
    }


def _empty_report(path: str | None) -> dict:
    title = os.path.basename(path).rsplit(".", 1)[0] if path else "problem"
    return {
        "ok": False,
        "action": "run",
        "title": title,
        "file": path,
        "method": None,
        "signature": "",
        "params": [],
        "paramsDetail": [],
        "cases": [],
        "passed": 0,
        "checked": 0,
        "total": 0,
        "available": 0,
        "errors": 0,
        "durationMs": 0.0,
        "warnings": [],
        "hiddenDuplicates": 0,
        "design": False,
        "unordered": False,
        "error": None,
    }


def _example_param_names(cases) -> set[str] | None:
    """Parameter names used by the examples (None when examples are positional)."""
    for case in cases:
        names = {k for k in case.get("inputs", {}) if k != "_positional"}
        if names:
            return names
    return None


def _choose_method(methods: list, names: set[str] | None):
    """methods = [(name, detail, signature), ...]; pick the one examples fit."""
    if not methods:
        return None
    if not names:
        return methods[0]
    best = methods[0]
    best_score = None
    for item in methods:
        pnames = {p["name"] for p in item[1]}
        score = 3 * len(names & pnames) - len(pnames - names)
        if best_score is None or score > best_score:
            best, best_score = item, score
    return best


def _parse_params_text(params_text: str) -> tuple[list[dict], list[str]]:
    detail: list[dict] = []
    rendered: list[str] = []
    for part in split_top_level(params_text):
        part = part.strip()
        if not part or part in ("*", "/"):
            continue
        if part.startswith("**"):
            part = part[2:].strip()
        elif part.startswith("*"):
            part = part[1:].strip()
        depth = 0
        quote = None
        esc = False
        colon = -1
        eq = -1
        for idx, ch in enumerate(part):
            if quote:
                if esc:
                    esc = False
                elif ch == "\\":
                    esc = True
                elif ch == quote:
                    quote = None
            elif ch in "\"'":
                quote = ch
            elif ch in "[{(":
                depth += 1
            elif ch in "]})":
                depth = max(0, depth - 1)
            elif depth == 0 and ch == ":" and colon < 0:
                colon = idx
            elif depth == 0 and ch == "=" and eq < 0 and (idx + 1 >= len(part) or part[idx + 1] != "="):
                if idx == 0 or part[idx - 1] not in "!<>=":
                    eq = idx
        has_default = eq != -1
        if colon != -1 and (eq == -1 or colon < eq):
            name = part[:colon].strip()
            annotation = part[colon + 1:eq if eq != -1 else len(part)].strip()
        elif eq != -1:
            name = part[:eq].strip()
            annotation = ""
        else:
            name = part.strip()
            annotation = ""
        if not name or not re.fullmatch(r"[A-Za-z_]\w*", name):
            continue
        if name in ("self", "cls"):
            continue
        detail.append({"name": name, "type": annotation, "hasDefault": has_default})
        rendered.append(f"{name}: {annotation}" if annotation else name)
    return detail, rendered


def _regex_signature(source: str, wanted: str | None, names: set[str] | None):
    """Signature recovery when ast.parse fails (e.g. a half-typed line)."""
    text = re.sub(r'""".*?"""|\'\'\'.*?\'\'\'', "", source, flags=re.S)
    lines = text.splitlines()
    classes: list[tuple[str, list[str]]] = []
    current: list[str] | None = None
    for raw in lines:
        stripped = raw.strip()
        if not stripped or stripped.startswith("#"):
            continue
        indent = len(raw) - len(raw.lstrip())
        m = re.match(r"^class\s+([A-Za-z_]\w*)\s*[:\(]", stripped)
        if indent == 0 and m:
            current = []
            classes.append((m.group(1), current))
            continue
        if indent == 0:
            current = None
            continue
        if current is not None:
            current.append(raw)

    def defs_of(block: list[str]):
        out = []
        i = 0
        while i < len(block):
            m = re.match(r"^\s+(?:async\s+)?def\s+([A-Za-z_]\w*)\s*\(", block[i])
            if not m:
                i += 1
                continue
            name = m.group(1)
            buf = block[i][m.end():]
            depth = 1
            quote = None
            esc = False
            tail = ""
            k = i
            while True:
                j = 0
                while j < len(buf):
                    ch = buf[j]
                    if quote:
                        if esc:
                            esc = False
                        elif ch == "\\":
                            esc = True
                        elif ch == quote:
                            quote = None
                    elif ch in "\"'":
                        quote = ch
                    elif ch == "(":
                        depth += 1
                    elif ch == ")":
                        depth -= 1
                        if depth == 0:
                            tail = buf[j + 1:]
                            break
                    j += 1
                if depth == 0:
                    params_text = buf[:j]
                    break
                k += 1
                if k >= len(block):
                    params_text = buf
                    tail = ""
                    break
                buf += "\n" + block[k]
            if not name.startswith("_"):
                detail, rendered = _parse_params_text(params_text)
                sig = f"{name}({', '.join(rendered)})"
                rm = re.search(r"->\s*(.+?)\s*:?\s*$", tail)
                if rm:
                    sig += " -> " + rm.group(1).strip().rstrip(":")
                out.append((name, detail, sig))
            i = k + 1
        return out

    if wanted:
        for cname, block in classes:
            if cname == wanted:
                methods = [d[0] for d in defs_of(block)]
                detail = [
                    {"name": "operations", "type": "str[]", "hasDefault": False},
                    {"name": "arguments", "type": "any[][]", "hasDefault": False},
                ]
                return cname, detail, f"{cname} \u00b7 " + "/".join(methods)

    ordered = [c for c in classes if c[0] == "Solution"] + [c for c in classes if c[0] != "Solution"]
    pool = []
    for cname, block in ordered:
        if cname in ("ListNode", "TreeNode", "Node"):
            continue
        pool.extend(defs_of(block))
    chosen = _choose_method(pool, names)
    if chosen is None:
        return None, [], ""
    name, detail, sig = chosen
    return name, detail, sig


def ast_signature(source: str, wanted: str | None = None, names: set[str] | None = None):
    """Read the Solution method signature without executing the file.

    Used by the IDE panel to build the case editor before anything has run,
    and also as a fallback when the module cannot be imported. For design
    problems (``class LRUCache`` plus an operations example) it reports the
    class and its public methods instead of a Solution method. When several
    public methods exist, the one whose parameters match the example inputs
    is chosen (helpers above the real method no longer steal the fields).
    """
    try:
        tree = ast.parse(source)
    except SyntaxError:
        return _regex_signature(source, wanted, names)

    def annotation(node):
        if node is None:
            return ""
        try:
            return ast.unparse(node)
        except Exception:
            return ""

    classes = [node for node in tree.body if isinstance(node, ast.ClassDef)]

    def methods_of(cls):
        out = []
        for item in cls.body:
            if not isinstance(item, (ast.FunctionDef, ast.AsyncFunctionDef)) or item.name.startswith("_"):
                continue
            args = item.args
            positional = list(args.posonlyargs) + list(args.args)
            defaults = list(args.defaults)
            first_default = len(positional) - len(defaults)
            default_names = {
                arg.arg for idx, arg in enumerate(positional) if idx >= first_default
            }
            for idx, default in enumerate(args.kw_defaults):
                if default is not None and idx < len(args.kwonlyargs):
                    default_names.add(args.kwonlyargs[idx].arg)
            all_args = positional + list(args.kwonlyargs)
            if all_args and all_args[0].arg in ("self", "cls"):
                all_args = all_args[1:]
            detail = []
            rendered = []
            for arg in all_args:
                ann = annotation(arg.annotation)
                defaulted = arg.arg in default_names
                detail.append({"name": arg.arg, "type": ann, "hasDefault": defaulted})
                rendered.append(f"{arg.arg}: {ann}" if ann else arg.arg)
            ret = annotation(item.returns)
            sig = f"{item.name}({', '.join(rendered)})"
            if ret:
                sig += f" -> {ret}"
            out.append((item.name, detail, sig))
        return out

    if wanted:
        for cls in classes:
            if cls.name == wanted:
                methods = [
                    item.name
                    for item in cls.body
                    if isinstance(item, (ast.FunctionDef, ast.AsyncFunctionDef)) and not item.name.startswith("_")
                ]
                detail = [
                    {"name": "operations", "type": "str[]", "hasDefault": False},
                    {"name": "arguments", "type": "any[][]", "hasDefault": False},
                ]
                return cls.name, detail, f"{cls.name} \u00b7 " + "/".join(methods)

    ordered = [cls for cls in classes if cls.name == "Solution"] + [
        cls for cls in classes if cls.name != "Solution"
    ]
    pool = []
    for cls in ordered:
        if cls.name in ("ListNode", "TreeNode", "Node"):
            continue
        pool.extend(methods_of(cls))
    chosen = _choose_method(pool, names)
    if chosen is None:
        return _regex_signature(source, wanted, names)
    return chosen


def params_detail(fn) -> list[dict]:
    try:
        sig = inspect.signature(fn)
    except (TypeError, ValueError):
        return []
    detail = []
    for param in sig.parameters.values():
        if param.name == "self":
            continue
        detail.append(
            {
                "name": param.name,
                "type": _annotation_label(param.annotation)
                if param.annotation is not inspect.Parameter.empty
                else "",
                "hasDefault": param.default is not inspect.Parameter.empty,
            }
        )
    return detail


def _param_defaults(fn) -> set[str]:
    """Parameter names that already have a default in the solution."""
    try:
        sig = inspect.signature(fn)
    except (TypeError, ValueError):
        return set()
    return {
        param.name
        for param in sig.parameters.values()
        if param.default is not inspect.Parameter.empty
    }


def _run_inner(path: str | None, namespace: dict | None, opts: dict) -> dict:
    report = _empty_report(path)

    if path and not os.path.exists(path):
        report["error"] = f"file not found: {path}"
        return report

    source = ""
    if path:
        with open(path, encoding="utf-8-sig") as fh:
            source = fh.read()

    examples = parse_examples(source)

    if path and opts["init"]:
        message = init_cases_file(path, examples, opts["cases"])
        report.update({"ok": True, "action": "init", "message": message, "total": len(examples)})
        return report

    warnings: list[str] = []
    custom = load_custom_cases(path, warnings, opts["cases"]) if path else []
    if opts["examples_only"]:
        custom = []
    if opts["custom_only"]:
        examples = []

    hidden = 0
    if custom and examples:
        seen = {_case_key(case) for case in examples}
        kept = []
        for case in custom:
            if _case_key(case) in seen:
                hidden += 1
            else:
                kept.append(case)
        custom = kept

    cases = examples + custom
    for index, case in enumerate(cases, 1):
        case["number"] = index

    hint = _design_hint(cases)
    report["method"], report["paramsDetail"], report["signature"] = ast_signature(source, hint, _example_param_names(cases))
    unordered = bool(re.search(r"\bany order\b", source, re.I))
    report["unordered"] = unordered

    report["warnings"] = warnings
    report["hiddenDuplicates"] = hidden
    report["total"] = len(cases)
    report["available"] = len(cases)

    if opts["list"]:
        report.update(
            {
                "ok": True,
                "action": "list",
                "cases": [_case_summary(case) for case in cases],
            }
        )
        return report

    if not cases:
        hint = f"  {os.path.basename(cases_path(path))}." if path else ""
        report["error"] = (
            "No test cases found.\n"
            "The problem header has no 'Input:'/'Output:' lines and there is no\n"
            f"{hint}\n"
            "Use --init-cases to create one from the examples, or add a case in LC Lab."
        )
        return report

    if opts["case"] is not None:
        chosen = [case for case in cases if case["number"] == opts["case"]]
        if not chosen:
            report["error"] = f"No case number {opts['case']} (1..{len(cases)})"
            return report
        cases = chosen

    report["total"] = len(cases)

    if namespace is None:
        try:
            namespace = _load_module(path).__dict__
        except Exception:
            report["error"] = "Could not import the problem file."
            report["traceback"] = traceback.format_exc()
            return report

    ensure_runtime(namespace)

    solution_cls = _find_solution(namespace)
    if solution_cls is None:
        hint_name = _design_hint(cases)
        if hint_name:
            design_cls = _find_design_class(namespace, hint_name)
            if design_cls is not None:
                return _run_design(design_cls, cases, report)
            report["error"] = f"Could not find `class {hint_name}` in this file."
            return report
        report["error"] = (
            "Could not find a `class Solution` in this file.\n"
            "Function problems need `class Solution`; design problems need the\n"
            "class named in the first operation of the example."
        )
        return report

    fn, params = _pick_method(solution_cls, cases, report.get("method"))
    if fn is None:
        report["error"] = "`class Solution` has no callable method."
        return report

    report["method"] = getattr(fn, "__name__", None)
    report["params"] = list(params)
    report["paramsDetail"] = params_detail(fn)
    report["signature"] = f"{report['method']}{_signature_text(fn)}"

    instance = solution_cls()
    annotations = _param_annotations(fn, params)
    run_started = time.perf_counter()
    results = []

    for case in cases:
        inputs = dict(case["inputs"])
        shown_inputs = copy.deepcopy(inputs)
        positional = inputs.pop("_positional", [])

        args, missing = [], []
        leftover = list(positional)
        for param in params:
            if param in inputs:
                args.append(inputs.pop(param))
                missing.append(False)
            elif leftover:
                args.append(leftover.pop(0))
                missing.append(False)
            else:
                args.append(None)
                missing.append(True)

        # A custom case may leave a parameter out on purpose (it has a default
        # such as k = 0). Do not pass None over that default.
        while args and missing[-1] and params[len(args) - 1] in _param_defaults(fn):
            args.pop()
            missing.pop()

        if inputs:
            args.extend(inputs.values())

        typed = [
            convert_arg(value, annotations[i] if i < len(annotations) else "")
            for i, value in enumerate(args)
        ]

        capture = io.StringIO()
        error = None
        result = None
        started = time.perf_counter()
        try:
            with contextlib.redirect_stdout(capture):
                result = fn(instance, *typed)
        except Exception:
            error = traceback.format_exc()
        duration_ms = (time.perf_counter() - started) * 1000

        # In-place problems (sort colors, rotate array, move zeroes...) return
        # None and the judge compares the array you were handed. Only do this
        # when a non-empty array is expected: a legitimate "empty result" also
        # returns None and the argument you were handed is untouched noise.
        expected = case["expected"] if case["has_expected"] else None
        if error is None and result is None and isinstance(expected, list) and expected:
            candidates = [normalise(argument) for argument in typed]
            lists = [c for c in candidates if isinstance(c, list)]
            chosen = None
            if case["has_expected"] and case["expected"] is not None:
                for candidate in lists:
                    if equal(candidate, case["expected"], unordered):
                        chosen = candidate
                        break
            if chosen is None and lists:
                # Show the mutated array even when it is wrong: a FAIL of
                # "None vs [0,1,2]" says nothing, the actual array does.
                chosen = lists[0]
            if chosen is not None:
                result = chosen

        shown = None if error else normalise(result)
        passed = None
        has_expected = bool(case["has_expected"])

        if error:
            if has_expected:
                report["checked"] += 1
            report["errors"] += 1
        elif has_expected:
            report["checked"] += 1
            passed = equal(result, case["expected"], unordered)
            if passed:
                report["passed"] += 1

        results.append(
            {
                "number": case["number"],
                "source": case["source"],
                "label": case["label"],
                "inputs": jsonable(shown_inputs),
                "positional": bool(positional),
                "expected": jsonable(case["expected"]),
                "expectedDisplay": repr(case["expected"]),
                "hasExpected": has_expected,
                "got": jsonable(shown),
                "gotDisplay": repr(shown),
                "passed": passed,
                "error": error,
                "stdout": capture.getvalue(),
                "customIndex": case.get("custom_index"),
                "durationMs": round(duration_ms, 3),
            }
        )

    report["cases"] = results
    report["durationMs"] = round((time.perf_counter() - run_started) * 1000, 3)
    report["ok"] = report["passed"] == report["checked"] and report["errors"] == 0
    return report


def _print_run_report(report: dict) -> None:
    for warning in report.get("warnings", []):
        print(warning)

    action = report.get("action")
    if action == "init":
        print(report.get("message", ""))
        return

    if action == "list":
        print(f"\n  {report['title']}: {report['total']} case(s)")
        for case in report["cases"]:
            print(f"    {case['number']:>3}  [{case['source']}] {case['label']}")
        print()
        return

    if report.get("error"):
        for line in report["error"].splitlines():
            print("  " + line)
        if report.get("traceback"):
            print(report["traceback"])
        return

    print()
    print("=" * 62)
    print(f"  {report['title']}")
    print("=" * 62)

    for case in report["cases"]:
        print()
        print(f"  Case {case['number']} [{case['label']}]: {_format_inputs(case['inputs'])}")

        if case["stdout"]:
            for line in case["stdout"].rstrip("\n").splitlines():
                print(f"          | {line}")

        if case["error"]:
            print("          FAIL   -> raised")
            print(case["error"].rstrip())
            continue

        if not case["hasExpected"]:
            print(f"          RUN    -> {case['gotDisplay']}   (no expected value)")
        elif case["passed"]:
            print(f"          PASS   -> {case['gotDisplay']}")
        else:
            print("          FAIL")
            print(f"            expected: {case['expectedDisplay']}")
            print(f"            got     : {case['gotDisplay']}")

    print()
    if report["checked"]:
        print(f"  {report['passed']}/{report['checked']} checked case(s) passed")
    else:
        print(f"  {report['total']} case(s) run, none had an expected value")
    print()


def run(path: str | None = None, namespace: dict | None = None, argv: list[str] | None = None) -> bool:
    """Entry point used by the footer in every problem file."""
    # The IDE reads the JSON report as UTF-8; make sure the pipe writes UTF-8
    # even on systems whose console code page is not UTF-8 (e.g. cp1252).
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except Exception:
            pass
    argv = list(argv or [])
    opts = _parse_cli(argv)

    real_stdout = sys.stdout
    sink = io.StringIO() if opts["json"] else None
    if sink is not None:
        sys.stdout = sink
    try:
        report = _run_inner(path, namespace, opts)
    finally:
        if sink is not None:
            sys.stdout = real_stdout

    if opts["json"]:
        report["log"] = sink.getvalue() if sink is not None else ""
        json.dump(jsonable(report), real_stdout, indent=2, ensure_ascii=False)
        real_stdout.write("\n")
        real_stdout.flush()
    else:
        _print_run_report(report)

    if not opts["fail_exit"]:
        return True
    return bool(report.get("ok"))


if __name__ == "__main__":
    target = sys.argv[1] if len(sys.argv) > 1 else None
    ok = run(target, None, sys.argv[2:])
    sys.exit(0 if ok else 1)


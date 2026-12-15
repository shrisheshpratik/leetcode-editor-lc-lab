# LeetCode Editor + LC Lab — solve, run & debug in your IDE

[![Release](https://img.shields.io/github/v/release/shrisheshpratik/leetcode-editor-lc-lab?style=flat-square&label=Release)](https://github.com/shrisheshpratik/leetcode-editor-lc-lab/releases/latest)
[![License](https://img.shields.io/github/license/shrisheshpratik/leetcode-editor-lc-lab?style=flat-square&label=License)](LICENSE)

**The full LeetCode Editor (sign in, load questions, submit) with LC Lab built in — run and debug Python solutions locally with your own test cases and real breakpoints, before you submit.**

- **LeetCode Editor panel** — sign in to leetcode.com / leetcode.cn, browse/filter questions, open them in the editor (Content / Solution / Submissions / Note), and submit.
- **LC Lab tool window** (right-hand stripe) — the problem's examples are parsed from the file header automatically:
  - **Run all** — every example + your custom cases on your local interpreter. PASS/FAIL per case, expected vs. got, stdout, timing.
  - **Per-case Run ▶ / Debug 🐛** — from each row or the Case detail header. Debug launches the IDE's real Python debugger, so breakpoints inside `class Solution` bind and stop.
  - **DEBUG TARGET banner** — always shows which case Debug will use; pin with *Use selected*, edit it, or debug from a row.
  - **Add case** — typed fields from the method signature (or raw JSON), stored in `<project>/.lc-lab/cases/<slug>.json`.
  - **Submit region untouched** — nothing is injected into submitted code.

<p align="center"><img src="doc/lc-lab/panel-run.png" alt="LC Lab panel after Run all: PASS / FAIL per case, case detail with expected vs got" style="width: auto;height: auto;max-width: 90%; max-height: 90%;"></p>

<p align="center"><img src="doc/lc-lab/debug-paused.png" alt="Debugger paused at a breakpoint inside class Solution, with inline variables" style="width: auto;height: auto;max-width: 90%; max-height: 90%;"></p>

---

## ⬇️ Download & install

**➡️ [Download the latest release (`leetcode-editor-9.0.1.zip`)](https://github.com/shrisheshpratik/leetcode-editor-lc-lab/releases/download/v9.0.1/leetcode-editor-9.0.1.zip)**

1. Download `leetcode-editor-9.0.1.zip` from the link above (or the [Releases page](https://github.com/shrisheshpratik/leetcode-editor-lc-lab/releases)).
2. In your IDE: **Settings → Plugins → ⚙ → Install plugin from disk…** and pick the downloaded zip.
3. Restart the IDE, configure a **Python SDK**, and configure the plugin (**File → Settings → Tools → LeetCode plugin**: site, code type Python, login).
4. Open the **LeetCode** tool window (left) to sign in and load questions; open a Python problem and show **LC Lab** (right stripe) to run/debug it locally. *LC Lab: Run / Debug* are also in the Run menu.

> **Requirements:** PyCharm **2026.2 or newer (build 262+), including 2026.3**, on Windows, macOS, or Linux, with a Python SDK configured. (On macOS: **PyCharm → Settings → Plugins → ⚙ → Install plugin from disk…**.)
>
> **Replaces the original:** this plugin has the same plugin ID as LeetCode Editor, so uninstall/disable the Marketplace one first — this build (based on upstream 9.0.0) includes everything it does, plus LC Lab.
>
> **On an older IDE (2024.2–2025.x)?** Use the standalone companion instead: [shrisheshpratik/lc-lab](https://github.com/shrisheshpratik/lc-lab) installs alongside the original LeetCode Editor and adds the same LC Lab panel.

---

## LC Lab: supported question shapes

| Shape | Supported |
| --- | --- |
| Plain functions (`twoSum`, `isValid`, …) | ✅ |
| Design / operations-array (`LRUCache`, `MinStack`, …) | ✅ |
| In-place answers (`rotate`, `sortColors`) | ✅ |
| “Return in any order” answers | ✅ |
| Linked list / tree nodes (`ListNode` / `TreeNode`) | ✅ |
| Long inputs wrapped in header comments | ✅ |
| Custom-judge / interactive problems | ❌ Not supported locally |

## LeetCode Editor basics

- **Configure once:** `File → Settings → Tools → LeetCode plugin` — `leetcode.com` or `leetcode.cn`, code type **Python**, login name/password, temp file path.
- **Toolbar:** Sign in/out, Refresh, Pick (random), Find, Session, Toggle List (All / Paginated / CodeTop), Settings, Clear cache.
- **Question menu (right-click):** open question/content, **Submit**, Submissions, Run Code, Testcase, favorite, Timer.
- **Editor tabs:** Content, Solution, Submissions, Note.

## Build from source

```powershell
.\gradlew.bat buildPlugin
```

Builds against the PyCharm platform in `gradle.properties` (`platformType`/`platformVersion`, currently PY 2026.3) and writes the zip to `build/distributions/`. Requires JDK 25 toolchain (auto-provisioned).

---

*Built on LeetCode Editor 9.0 (Apache License 2.0 — see `LICENSE`) with LC Lab added.*

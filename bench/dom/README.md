# DOM benchmark

Compares hammer's DOM renderer in the working tree with an earlier version:
both are `:advanced` builds of the same app, measured alternately in headless
Chromium. It is for judging a change to hammer. For hammer against other
frameworks see [docs/performance.md](../../docs/performance.md).

```sh
bb bench-dom --ref origin/main              # working tree against main (git fetch first)
bb bench-dom --ref origin/main --layout     # with style and layout included
bb bench-dom --ref v0.1.3 --scenario tpl,swap
bb bench-dom                                # working tree only, absolute times
```

| Option | Default | |
|---|---|---|
| `--ref GITREF` | none | version to compare with (tag, branch, commit); only its `src` is used |
| `--scenario a,b` | all | scenarios to run, by name or start of name (`tpl`) |
| `--iterations N` | 25 | measured runs per page; four fresh pages per variant |
| `--layout` | off | force layout inside the measured time |
| `--no-build` | off | reuse the previous builds |

All scenarios with `--ref` take about 3 minutes; pick some with `--scenario`
while working. Leave the machine idle meanwhile.

Browser: `/snap/bin/chromium`, override with `CHROME=/path/to/chrome`.

## Reading the numbers

- The ref is measured twice. **"same again" is the noise**: a difference no
  larger than that column's says nothing. `events200` is especially noisy.
- Times are the 30th percentile, in ms, and end when hammer has written the
  DOM. The browser's layout comes on top, so check gains on creating rows
  with `--layout`; they often mostly vanish.

## Scenarios

1,000 items unless the name says otherwise.

| Scenario | |
|---|---|
| `create1k`, `create10k`, `replace1k`, `append1k`, `clear1k`, `update10th`, `select`, `swap`, `remove`, `reverse` | a table of id-only row components, like js-framework-benchmark |
| `prop-create`, `prop-tick` | rows that get their data as props; `tick` re-renders the parent only |
| `tpl-create`, `tpl-tick`, `tpl-remove` | items inline in a `for`, with `:class` and `:style` |
| `plain-create`, `plain-tick` | hiccup from a helper fn, which isn't compiled |
| `dash-create`, `dash-all` | cells with several `:style` properties; `all` changes every value |
| `events200` | 200 events, each changing one cell |

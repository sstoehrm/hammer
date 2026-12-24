---
name: hammer-internals
description: Use when working on hammer itself in this repository (src/hammer, its tests, benchmarks and examples) — reading, modifying or debugging the dom/cells/trie/scheduler/events/draw/canvas/gl/macros code, the update pipeline, compiled templates, binding kinds, keyed diff, or defdraw/defloop internals. For building an app with hammer, use the hammer-app plugin skill instead.
---

# hammer internals

## Overview

re-frame-style events without React or subscriptions. Components name the db paths
they read. A path trie marks only the instances whose paths changed. Each instance
diffs only its own hiccup, and child components are diff boundaries. The public API
and an example are in `docs/develop-with-a-hammer.md`; this skill covers what only the source shows.

## Files

| File | Responsibility |
|---|---|
| `core.clj` | `defc` macro: classifies bindings, computes deps by symbol name, compiles literal hiccup to templates |
| `macros.clj` | binding compilation shared by `defc` and `defdraw`/`defloop`: `binding-spec`, `deps-of`, `is?-form?` (recognizes `is?` unqualified or qualified on any facade — `hammer.core`, `hammer.app`, `hammer.canvas`, `hammer.gl` — or an alias of one), `draw-def` (shared expansion for `defdraw`/`defloop` in `canvas.clj`/`gl.clj`) |
| `core.cljs` | DOM facade: re-exports `hammer.app`, `defc`, `mount!` (2-arity keeps db) |
| `app.cljs` | shared event API used by every facade: `reg-event`, `reg-fx`, `dispatch`, `dispatch-sync`, `is?` |
| `events.cljs` | handler/fx registry, microtask queue, `set-db!`, effect processing |
| `trie.cljs` | path subscriptions; `notify!` walks only changed branches; per-node `is?` index value → cells |
| `cells.cljs` | `Instance` slots (`vals`, plus a `Cell` holding path/value/stale flag per path, `is?` or local slot): `create`, `set-props!`, `refresh!`, `render`, `destroy!`; `Comp`'s optional `Host` (`run`/`create`/`destroy`) lets `dom.cljs` delegate a component to a non-DOM renderer, and the single `sched/set-runner!` dispatches to it or to the default (`dom/update-inst!`); also the root registry (`unmount-root!`/`set-root!`/`unmount-roots!`, container el → unmount fn) shared by `dom/mount!` and `draw/mount!` |
| `scheduler.cljs` | dirty set, one microtask flush, sorted by depth |
| `dom.cljs` | hiccup → VNode, create/patch/unmount, attrs, keyed diff, roots, `:tpl` templates and holes; a `:comp` vnode whose component has a `Host` delegates create/patch/unmount to it instead of the normal DOM path (see Draw components) |
| `draw.cljs` | shared draw runtime for `hammer.canvas`/`hammer.gl`: the per-instance runner (`run-host!`), the rAF queue and shared frame loop (`frame!`), the canvas host (size/DPR sync, `ResizeObserver`, `:on-*` listeners, `:attrs`), `Backend`/`register-backend!`, and standalone `mount!` for a bare canvas |
| `canvas.cljs` | Canvas 2D facade: re-exports `hammer.app` and `draw/mount!`, registers the `:canvas` backend (`getContext "2d"`, `setTransform` for DPR); `canvas.clj` has its thin `defdraw`/`defloop` macros (call `macros/draw-def`) |
| `gl.cljs` | WebGL2 facade: registers the `:gl` backend — one `WebGL2RenderingContext` per component (`getContext "webgl2" context-attrs`), viewport set before every draw, `:fallback`/`:on-unsupported` when unavailable (logged once per page), `webglcontextlost`/`webglcontextrestored` handling (`:dispose` / re-`:init` and redraw, loop clock freezes while lost), and releasing the context (`WEBGL_lose_context`) on unmount for a canvas hammer created (an adopted canvas keeps its context across remounts — see `State`'s `adopted?`); `gl.clj` has its `defdraw`/`defloop` macros |
| `state.cljs` | `app-db` atom and root trie node |
| `attrs.cljs` | `set-plain!`: how an attribute value is written (`nil`/booleans/enumerated `"true"`/`"false"`), shared by `dom.cljs` and the canvas `:attrs` in `draw.cljs` (no deps, so the draw bundles stay free of `hammer.dom`) |
| `http.cljs` | the `:http` fx, registered on require: fetch with `AbortController` (timeout, `:abort-key` via an in-flight map keyed by value), body/params encoding, success/failure dispatch, `set-fetch!` to replace fetch; not required by any facade |
| `track.cljs` | tracks (`:hammer.track/register`/`dispose` fx): each is a `Comp` with one `:path` spec per path, no body, and a shared `Host` whose `run` (`step!`) calls `refresh!` and dispatches `(event-fn vals…)`; the instance's `vnode` slot holds `{:id :f}`; registry keyed by value; `reset-app!` calls `dispose-all!` |
| `tubes.cljs` | tubes (`:hammer.tubes/create`/`send`/`destroy` fx): per id a `#js` state (socket, outgoing queue of EDN strings, attempt, timer, connected/closed) in a value-keyed map; `connect!` wires the socket, `onclose` reconnects with backoff unless `closed`; frames read with `cljs.reader/read-string` (EDN) and dispatched; `set-websocket!` for tests; `reset-app!` calls `destroy-all!` |
| `log.cljs` | `report!` — every `hammer:` error/warning goes through it (no hammer deps, so every ns can require it): to the test collector when on, then to the reporter (`on-error!`, default console) |
| `testing.cljs` | sync `flush!` and `frame!` (both end with `check-errors!`: throw on collected `:error` reports), `expect-errors`, render counters, `reset-app!`; loading it turns on `hammer.log`'s collector |

## Update pipeline

1. `dispatch` queues the event, and `drain!` runs in a microtask. `dispatch-sync` processes now and then `sched/flush!`, and throws if called inside a handler. Its `:dispatch` effect is still queued, so that event renders later.
2. `process!` calls `(apply handler @app-db (rest ev))` (the args, without the event id). `nil` is ignored. With an effect map it applies `:db` → `set-db!`, then `:dispatch` (one event), then every other key through `run-fx!`.
3. `set-db!` → `trie/notify!`: marks the cells at each visited node and descends into child `k` only when `(get old k)` is not `identical?` to `(get new k)`. So `[:todos]` fires on any todo change, `[:todos 1]` only when that entry changes, and `[]` on every change. This relies on structural sharing. A node with more than 16 children under two PersistentHashMaps visits only the keys a structural diff of the two tries reports (identical sub-nodes skipped, so one changed entry of 1000 costs O(1)), unless a sample of 8 children says most values changed (wholesale replace), where looking up every child is cheaper. A visited node's `is?` index marks only the cells compared to the old value and to the new value, and none when the two are `=`; cost is independent of how many instances compare against that path. Children and `is?` values are keyed with value semantics but without persistent maps where possible: numbers/strings/booleans/nil in a js/Map by value, keywords in a js/Map by fqn (a runtime `(keyword "a")` finds `:a`; `"a"` never does), anything else in a persistent map (children) or a `(hash v)`-bucketed js/Map (`is?` values). A node's cells are nil, one cell, or a js/Set.
4. `cells/mark!` sets the `Cell`'s stale flag → `sched/schedule!` queues the instance once → one `queueMicrotask` flush, after the event drain (also a microtask) so a batch of events renders once, before paint.
5. `flush!` sorts the dirty instances by depth (parents first; ties keep schedule order) and runs the runner (`dom/update-inst!`, or a draw component's `Host`'s `run` — see Draw components) on those still dirty. Anything marked during the flush runs in a follow-up microtask.
6. `refresh!` recomputes stale slots in binding order. A prop, path or derived slot counts as changed only if its new value is not `=` to the old one. A marked `:local` slot always counts as changed, so its dependents recompute. The body renders only if a slot it names (by symbol, as for deps) changed; a slot that only feeds later bindings, or a prop the body never names, recomputes without a render.
7. On a change, the body renders → `normalize` → `patch!` against the instance's own previous vnode. A compiled body yields a `:tpl` vnode (see below), patched hole by hole.
8. A child `:comp` vnode is a boundary. The child instance is reused, `set-props!` compares args with `=`, and on a change `update-inst!` runs on the child immediately. That clears the child's dirty flag, so the flush skips it (one render per flush).

## Compiled templates

`defc` compiles every literal element vector in hiccup position: the body's
value, the tails of `if`/`if-not`/`if-let`/`if-some`/`when*`/`let`/`do`/`cond`/`case`,
the body of `for`, and children of such elements. Each becomes a template
(`hammer.dom/template`, a `def` named `<comp>__tplN`): static skeleton hiccup
built once and `cloneNode`d per instance, plus a VNode `:tpl` whose `attrs` holds
the hole values (in post-order: kids before their element's attrs), `kids` the
hole nodes (resolved by generated firstChild/nextSibling code), `inst` the
per-hole regions. Update writes only holes whose value is not `identical?`;
`:value/:checked/:selected` are re-applied against the live element every render.

| Position | Compiled as |
|---|---|
| literal string/number/keyword/`true` child, literal attr value | static in the skeleton (`nil`/`false` children vanish) |
| other child expression | kid hole: text node for scalars, a region of vnodes for vectors/seqs/templates (switches at runtime) |
| sole child of its element | kid hole owning the element (no anchor); otherwise the hole's text node is the region's end anchor |
| `for` with one body form, as such a child | a loop that pushes normalized items into a `dom/Kids` array (no lazy seq), which becomes the region's kids as is; runs during the render, so a throwing item keeps the whole old DOM |
| `:style` map literal, keyword keys, at most 8 | leading literal properties static; every property from the first dynamic one on is its own hole (kind 8), written in source order because a later one may override part of a shorthand |
| `:class`, other `:style`, other attrs with non-literal value | attr hole (`:class` joined with the tag's classes; a string `:style` sets `cssText`) |
| `:key` in a keyword-keyed literal attrs map | the template's key (unless `^{:key}` metadata is given), removed from the attrs; `normalize` does the same for plain hiccup |
| `:on-*`, `:ref`, `:value/:checked/:selected` | always holes (expandos/properties aren't cloned) |
| non-literal second item `[:td x]` | kid hole, but the whole template renders as plain hiccup whenever `x` is a map |
| attrs map with non-keyword keys, non-keyword tag | plain hiccup (children still compiled) |
| `[c & args]` with a symbol head (component vector) | a `:comp` VNode built in place (key from `^{:key}`, args = the vector) when `c` is a component at runtime; otherwise the plain vector |

Not compiled: binding inits, component args, args of any other call, and
`hammer.dom/mount!` hiccup. A compiled vnode is mutable, so these positions
keep plain data (a value reused twice must not be one DOM node).

## defc binding kinds

| Init form | Kind | Decided | Recomputed when |
|---|---|---|---|
| positional prop | `:prop` | — | parent passes a non-`=` arg |
| vector literal `[:a id]` | `:path` | macro time | path's deps change (re-registers in the trie) or the trie marks it |
| `(is? path v)` (whole init) | `:eq` | macro time, by symbol (`is?`, or qualified on any facade — `hammer.core`, `hammer.app`, `hammer.canvas`, `hammer.gl` — or an alias of one) | path's or `v`'s deps change (re-registers) or the trie marks it; value is `(= (get-in db path) v)` |
| evaluates to an `IWatchable` | `:local` | runtime, at `create` | never re-run; watch marks when the value is no longer `identical?` |
| anything else | `:derived` | runtime, at `create` | a named dep (prop or earlier binding) changed |

Deps are the slot symbols that appear anywhere in the init form (by name, so a shadowing
`let` counts too). A global atom deref'd as `@g` in the body or a binding init is
**auto-bound** (`macros/auto-bind`, macro time): a hidden binding `g__autoN g` goes in
front of the others (a watched `:local` when `g` is an atom, `:derived` otherwise) and
that slot is added to the deps of the body or init that derefs `g`
(`macros/deps-with`), so the component re-renders and dependent bindings recompute
when `g` changes. **The code is emitted unchanged** and keeps reading `@g`; the pass
only analyses it, so a wrong guess costs an extra watch, never a wrong value (the
watch is on the atom `g` held at create; a later re-`def` of `g` is read, not
watched). Only subtrees containing a deref are scanned. Binders are modeled on
`let`/`let*`/`loop`/`when-let`/`if-let` (else branch outside)/…/`for`/`doseq` (with
`:let`), `letfn` and `try`/`catch`; binding-free core macros (`when`, `cond`, `case`,
`->`, `binding`, …) are scanned as written; any other macro is expanded for the scan
only (so it runs twice: here, with the body's locals added to `&env`, and in the real
compile; one that throws during the scan is scanned unexpanded). Destructuring is over-approximated (every symbol, and the names in
`:keys`/`:syms`/`:strs`). Only plain user vars are auto-bound: not `js/…`,
`cljs.core`, macros, fns (`:fn-var`) or dynamic vars. Not tracked: props and bindings
(even ones bound later in the vector), locals, derefs inside `fn`/`#()` (render-time
lambdas like `(map (fn …))` included), `quote`/`comment`, `@^:once g`, non-symbol
targets, derefs in helper fns, and vars not yet defined where the component is
(cljs warns "undeclared Var" there anyway). `@hammer.state/app-db` is never auto-bound (it would
re-render on every db change): it emits the analyzer warning
`:hammer.macros/app-db-deref` at the nearest enclosing form's line (bound on at the
warning site, so plain cljs builds show it too unless set to `false`).

`defdraw`/`defloop` (`hammer.canvas`, `hammer.gl`) share this same binding compilation
(`hammer.macros`), so the same table applies to their `props`/`bindings`.

## Draw components

`defdraw`/`defloop` build a component whose `Comp` carries a `hammer.cells/Host`
(`run`/`create`/`destroy`) instead of relying on `hammer.dom`'s own render path —
this is the **host hook**: a `:comp` vnode is unchanged, but wherever `hammer.dom`
would create, patch or unmount the instance itself, it first checks `cells/host` on
the component and, when one is present, delegates instead: `create!` calls
`(create host inst host-render nil)` for the node; `patch!` calls `set-props!` and,
if anything changed, `(run host inst)` in place of `update-inst!`; `unmount!` calls
`(destroy host inst)` in place of `unmount!`+`cells/destroy!`. `hammer.dom` never
requires `hammer.draw`; it only knows this `Host` shape.

Each draw instance's `Host`'s `run` is `hammer.draw/run-host!` — the **per-component
runner** the scheduler calls instead of `dom/update-inst!` (`hammer.cells`'s single
`sched/set-runner!` dispatches on whether the instance's `Comp` has a host). On a mark,
the scheduler's flush calls `run-host!`, which calls `cells/refresh!` (props, path,
`is?` and derived slots, same as `defc`) and, if a slot the opts or draw fn name
changed, re-evaluates them (`rerender!`) and `queue!`s the instance — it never draws
in the microtask. `rerender!` re-applies size, `:attrs` and `:on-*` listeners only when
the new opts are not `=` to the last applied ones (`State.opts` is nil before the first
render, so that one always applies).

Draw components **only draw in `frame!`**: one shared `requestAnimationFrame` loop
(requested only while something is queued or a mounted `defloop` has `:run?` truthy)
that, each frame, calls `draw!` on every queued or running instance once, in mount
order (`State.order`, an increasing sequence number), before the browser paints. A
running `defloop`'s clock (`:t`/`:dt`/`:n`, `advance!`) moves only on frames where it
actually draws: while it can't (zero size, no draw arg yet — e.g. `hammer.gl`'s
WebGL2 context is lost — no draw fn, or a failed `:init`), `:t` and `:n` stand still
and `State.last` is reset, so the next drawn frame gets `:dt` 0. A failed opts/draw-fn
re-evaluation (`broken`) does *not* stop a running loop: `will-draw?` lets it keep
drawing with the previous opts/f, clock included — only a `defdraw` or a non-running
`defloop` actually stands still on that failure.

State (the canvas element, DPR, size, listeners, the current opts/draw fn, `:init`
result, loop timing) is kept in `hammer.draw/State`, held in **the instance's `vnode`
field** — `defc` uses that same field for its DOM vnode, so a draw `Comp`'s host just
repurposes it for a different kind of per-instance state, with no new slot on
`cells/Instance`. `State.ext` is a slot a backend may use for its own per-instance
extension state — `hammer.gl` keeps its DOM wrap span, a `lost` flag and its
`webglcontextlost`/`webglcontextrestored` listeners there. `State.broken`/`adopted?`
are documented in `draw.cljs` above the `State` deftype: `adopted?` is true when the
canvas came from `mount!` on an existing `<canvas>` (not one hammer created), and a
backend's `teardown!` should release backend resources tied to the canvas (e.g.
`hammer.gl`'s `WEBGL_lose_context`) only when `adopted?` is false — an adopted canvas
may be remounted, and the browser returns the same underlying context for the same
canvas, so releasing it would leave the next mount unable to recover.

`hammer.gl`'s context-loss handling is backend-specific, built on this same runtime:
on `webglcontextlost` it default-prevents the event (so the browser is allowed to
restore it later), warns once (naming the component) via `draw/component-name`, runs
`draw/dispose!` (which runs `:dispose` and marks the state for a new
`:init`), and stops — `will-draw?` then returns false until the context comes back, so
a `defdraw` sits still and a running `defloop`'s clock freezes on the next frame that
can't draw. On `webglcontextrestored` it calls `draw/queue!`, which requests a frame;
`:init` runs again there since `draw!` sees `inited` still `false`.

## Gotchas

| Symptom | Cause |
|---|---|
| Child re-renders on every parent render | inline `fn` prop is never `=`; pass an event vector or bind the fn in the parent |
| `(.-currentTarget e)` is the mount container | handlers are delegated from the container's capture listener; a fn handler is always called `(h e el)`, el its own element (a multi-arity handler needs a 2-arity) |
| `:aria-expanded false` writes `"false"`, `:disabled false` removes | `set-plain!`: booleans on `draggable`/`spellcheck`/`contenteditable`/`writingsuggestions`/`aria-*` become `"true"`/`"false"`; on other attrs `true` → `""`, `false` → removed |
| `(atom x)` ignores new `x` | the init runs once per instance; remount via a `^{:key}` change in a fully keyed list |
| `(vector a b)` vs `[a b]` | the literal is a path; the call is a value |
| "handler for :x returned no known effect keys (…)" (reported, no throw) | handler returned `db` (or its only fx was never `reg-fx`ed): nothing runs. If any key is `:db`, `:dispatch` or a registered fx, the map is processed normally and each unknown key reports "no fx registered for" |
| List items keep the wrong DOM | keyed diff needs **every** kid keyed, with unique keys; otherwise index diff (+ warn for duplicates, and in dev builds (`goog.DEBUG`) for a list mixing keyed and unkeyed kids) |
| Input value "fights" typing | `:value/:checked/:selected` are compared to the live element, so the db must hold the current value |
| `:ref` gets `nil` | called with `nil` on unmount; refs run after insertion into the document |
| Body shows stale global/db state | the body re-runs only when a slot it names changes. `@global` written in the body or a binding init is auto-bound; one read inside any fn (render-time lambdas too) or a helper fn is not, so bind it (`[g some-atom]`). `@app-db` warns: use a path binding |
| SVG element created as HTML | `create!` threads the namespace (`:svg` → SVG, `foreignObject` kids → HTML); paths that only have the parent element use `kid-ns` of it; a `Tpl` keeps one prototype per namespace (`proto`/`svg-proto`) |
| Extra empty text node in `childNodes` | a `nil` kid hole, or a hiccup-valued hole among siblings, keeps its (empty) text node; invisible to `innerHTML`/`children`/`:empty` |
| Throw doesn't crash the app | binding init → nil slot; body throw → old DOM kept; the runner catches per instance. It is reported through `hammer.log/report!`: the console (or the `on-error!` reporter), and a throw from the next `testing/flush!` |
| `:style {:backgroundColor …}` does nothing | style keys are CSS names (`:background-color`); dev builds warn. A string `:style` sets `cssText` |

## Performance work

- **Measure before and after**, in a real browser, on `:advanced` builds of both
  versions, alternating between them; also compare the old build with itself:
  differences of 5–15% on sub-5 ms operations are often noise. jsdom timings and
  dev builds say nothing. `bb bench-dom --ref origin/main` does all this (`--layout`
  includes layout; `bench/dom/README.md`). The reference is js-framework-benchmark (numbers and
  the ideas already in place: `docs/performance.md`); canvas: `bb bench-canvas`.
- js-framework-benchmark covers only id-only row components. Also measure a list whose items are
  inline in a `for`, plain hiccup from a helper fn, and `:class`/`:style`
  collections: they run different code (`set-hole!`, `normalize`/`set-attrs!`).
- `vector?`, `seq?`, `coll?` and `satisfies?` are slow (`native-satisfies?`) for
  strings, numbers and deftypes without protocols such as `VNode`. On a
  per-hole or per-kid path, test `scalar?` or `(instance? VNode x)` first.
- Tried without gain: batching runs of moved nodes into a fragment (moves are
  native time), and inserting new items without a fragment (less script time,
  nothing left once layout is included). Script-only gains on creating rows
  mostly vanish in layout; measure both.
- There, use `reduce-kv`/`reduce` instead of `doseq` or lazy seqs, `aget`
  instead of destructuring JS arrays, `keyword-identical?` for keywords, and
  `identical?` for strings (it is `===`); `=` and `not=` are function calls.

## Testing

Use `hammer.testing/flush!` (drain + flush, max 10 rounds) instead of awaiting
microtasks; it (and `frame!`) throws when hammer reported an `:error` since the
last check. `dispatch-sync` alone never throws for one: end such tests with
`check-errors!` (or use it as an `:after` fixture).
Wrap code that triggers errors on purpose in `expect-errors` (it returns the
reports) or `hammer.test-util/capture-errors`/`capture-warnings` (which do that
and also return the console args). Use `renders`/`reset-renders!` to assert which
components re-rendered and `reset-app!` as a `:before` fixture. Run with
`npm test`; `bb loc` reports the core size. CI also runs
`clojure -M:lint --fail-level error --lint src test examples/*/src size bench/canvas/src bench/dom/src`,
`bb sizes` (fails if a bundle carries another variant's namespaces) and
release builds of the benches and examples, where a warning can be an error.

When public behavior changes, update `docs/develop-with-a-hammer.md` and the
`hammer-app` skill (`plugins/hammer-app/skills/hammer-app/`) in the same change.
Users get the skill from the latest release tag, not from `main`.

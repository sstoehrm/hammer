(ns hammer.tpl-test
  "Compiled templates (defc) against the same hiccup mounted uncompiled."
  (:require [cljs.test :refer [deftest is use-fixtures]]
            [hammer.test-env]
            [hammer.state :as state]
            [hammer.events :as events]
            [hammer.dom :as dom]
            [hammer.testing :as t]
            [hammer.core :refer [defc]]
            [hammer.test-util :refer [capture-errors]])
  (:require-macros [hammer.tpl-macros :refer [defboth]]))

(use-fixtures :each {:before t/reset-app!})

(defn- container []
  (let [el (.createElement js/document "div")]
    (.appendChild (.-body js/document) el)
    el))

(declare shape)

(defn- shape-kids
  "Child nodes as data; adjacent text merged and empty text dropped, since
  both are invisible (a template keeps an empty text node at a nil hole)."
  [^js n]
  (->> (js/Array.from (.-childNodes n))
       (map shape)
       (partition-by string?)
       (mapcat (fn [xs] (if (string? (first xs)) [(apply str xs)] xs)))
       (remove #{""})
       vec))

(defn- shape
  "A node as data: tag, attributes as a map (order-insensitive), live form
  properties, children."
  [^js n]
  (if (= 3 (.-nodeType n))
    (.-data n)
    (into [(.-tagName n)
           (into (sorted-map)
                 (comp (map (fn [^js a] [(.-name a) (.-value a)]))
                       ;; an emptied style leaves style="" after any patch, compiled or not
                       (remove #(= % ["style" ""])))
                 (js/Array.from (.-attributes n)))
           (case (.-tagName n)
             "INPUT" {:value (.-value n) :checked (.-checked n)}
             "SELECT" {:value (.-value n)}
             "OPTION" {:selected (.-selected n)}
             nil)]
          (shape-kids n))))

(defn- check!
  "Mounts [comp] once and, for each db state, compares its DOM with a fresh
  uncompiled mount of (plain vals-of-ks). stable?: the compiled root element
  must be the same node throughout. Returns the compiled container."
  ([comp plain ks states] (check! comp plain ks states true))
  ([comp plain ks states stable?]
   (let [el (container)
         ref (container)]
     (events/set-db! (first states))
     (dom/mount! [comp] el)
     (let [root (.-firstChild el)]
       (doseq [[i st] (map-indexed vector states)]
         (when (pos? i)
           (events/set-db! st)
           (t/flush!))
         (dom/mount! (apply plain (map #(get st %) ks)) ref)
         (is (= (shape-kids ref) (shape-kids el)) (str "state " i " " (pr-str st)))
         (when stable? (is (identical? root (.-firstChild el)) (str "root kept, state " i)))))
     el)))

;; ---- compiled output equals uncompiled output

(defboth static-body [a]
  [:div.a#x {:title "t" :data-n 1 :hidden true :style {:color "red"} :class ["k" nil "l"]}
   [:span "hi"] "text" 12 nil false true [:b.c] [:i {:disabled false}]])

(deftest static-body-matches
  (check! static-body static-body-plain [:a] [{:a 1} {:a 2}]))

(defboth text-holes [a b]
  [:p "hi " a " " b [:em a]])

(deftest text-holes-match
  (check! text-holes text-holes-plain [:a :b]
          [{:a "x" :b 1} {:a 3 :b "y"} {:a nil :b ""} {:a "" :b false} {:a true :b 0}
           {:a :kw :b 1.5} {:a "x" :b 1}]))

(defboth maybe-attrs [a b]
  [:div a [:span b]])

(deftest maybe-attrs-second-item-matches
  (check! maybe-attrs maybe-attrs-plain [:a :b]
          [{:a "t" :b 1} {:a {:id "q" :class "c"} :b 2} {:a nil :b 3} {:a [:b "x"] :b 4}
           {:a {:title "z"} :b 5} {:a "back" :b 6}]
          false))

(defboth class-holes [a b]
  [:ul [:li.base {:class a} "x"] [:li {:class a} "y"] [:li#i.p.q {:class b}]])

(deftest class-holes-match
  (check! class-holes class-holes-plain [:a :b]
          [{:a nil :b "on"} {:a "on" :b nil} {:a ["p" nil "q"] :b [nil nil]} {:a "" :b ""}
           {:a [nil nil] :b ["z"]} {:a nil :b nil}]))

;; both variants share class-str and push-kid!, so the values are spelled out here
(defboth scalar-kinds [c k] [:p {:class c} k])

(deftest class-and-kid-values
  (doseq [[c cls] [[["a" nil "b"] "a b"] [[] ""] [[nil] ""] [["" "x"] " x"] [["a" :b 3 false] "a :b 3 false"]
                   [(list "a" "b") "a b"] [#{"a"} "a"] [(map str [1 2]) "1 2"] ["s" "s"] [7 "7"] [nil nil]]
          [k txt] [[0 "0"] ["" ""] [nil ""] [false ""] [true "true"] [:k ":k"] [(list 1 nil [:b 2] "x") "12x"]]]
    (reset! state/app-db {:c c :k k})
    (doseq [hic [[scalar-kinds] (scalar-kinds-plain c k)]]
      (let [el (container)]
        (dom/mount! hic el)
        (is (= [cls txt] [(.getAttribute (.-firstChild el) "class") (.-textContent el)]) (pr-str c k))))))

(defboth style-and-attrs [a b c]
  [:div {:style a :href b :data-x c :disabled c} [:a {:href b :title "static"} "l"]])

(deftest style-and-attr-holes-match
  (check! style-and-attrs style-and-attrs-plain [:a :b :c]
          [{:a {:color "red"} :b "/x" :c true} {:a {:color "blue" :width "1px"} :b nil :c false}
           {:a nil :b "/y" :c 7} {:a {} :b "/y" :c nil} {:a {:width "2px"} :b :k :c "s"}]))

(defboth form-props [a b c]
  [:form
   [:input {:value a :type "text"}]
   [:input {:type "checkbox" :checked b}]
   [:select {:value c} [:option {:value "x"} "X"] [:option {:value "y"} "Y"]]
   [:select {:value c} (for [o ["x" "y"]] ^{:key o} [:option {:value o :selected (= o c)} o])]])

(deftest value-checked-selected-match
  (check! form-props form-props-plain [:a :b :c]
          [{:a "v" :b true :c "y"} {:a nil :b false :c "x"} {:a 3 :b nil :c "y"} {:a "w" :b 1 :c "x"}]))

(defboth branches [a b]
  [:div "a" (when a [:b a]) (if b [:i "yes"] "no") [:span "z"]
   (case a 1 [:em "one"] 2 "two" nil) (cond (= b 1) [:u b] b (str b "!")) (let [c (str a b)] [:s c])])

(deftest when-if-case-cond-let-match
  (check! branches branches-plain [:a :b]
          [{:a 1 :b 1} {:a nil :b nil} {:a 2 :b true} {:a 1 :b "q"} {:a 3 :b nil} {:a 1 :b 1}]))

(defboth lists [a b]
  [:div
   [:ul (for [x a] ^{:key x} [:li {:class (when (odd? x) "odd")} x])]
   [:ol (for [x a] [:li x (when (= x b) [:b "!"])])]
   [:section [:h1 "t"] (for [x a] ^{:key x} [:p x]) [:footer "f"] (map (fn [x] [:i x]) a)]])

(deftest keyed-and-unkeyed-lists-match
  (check! lists lists-plain [:a :b]
          [{:a [1 2 3] :b 2} {:a [3 1 2 4] :b 4} {:a [] :b nil} {:a [5] :b 5}
           {:a [2 5 1 7 3] :b 1} {:a (range 10 0 -1) :b 3} {:a [1 2 3] :b 2} {:a [8 9] :b 8} {:a [1 2 3] :b 2}]))

(defc child [id] [v [:vals id]] [:b {:data-id id} "c" id ":" v])

(defboth nested [a b]
  [:div [:header b] (for [id a] ^{:key id} [child id]) [child 99] (when b [child 7])])

(deftest nested-components-match
  (check! nested nested-plain [:a :b]
          [{:a [1 2] :b "h" :vals {1 "x" 2 "y" 7 "s" 99 "n"}}
           {:a [2 1 3] :b nil :vals {1 "x" 2 "Y" 3 "z" 99 "n"}}
           {:a [] :b "h2" :vals {99 "N" 7 "S"}}
           {:a [3] :b "h3" :vals {3 "z3" 99 "N" 7 "S"}}]))

(defboth switching [a]
  [:div [:p "pre" a "post"] [:p a] [:ul a]])

(deftest hole-switches-between-text-and-hiccup
  (check! switching switching-plain [:a]
          [{:a "t"} {:a [:b "x"]} {:a (list [:i 1] [:i 2])} {:a nil} {:a 5} {:a [:b "y"]}
           {:a (list)} {:a "t2"} {:a (for [i (range 3)] ^{:key i} [:li i])} {:a false}]))

(defboth root-switch [a]
  (if a [:p {:title a} a] [:span "none"]))

(deftest body-branches-are-separate-templates
  (check! root-switch root-switch-plain [:a] [{:a "x"} {:a nil} {:a "y"} {:a "z"}] false))

;; ---- reuse, refs, handlers, render counts

(events/reg-event :set (fn [db k v] {:db (assoc db k v)}))
(events/reg-event :relabel (fn [db id s] {:db (assoc-in db [:rows id :label] s)}))
(events/reg-event :tpl/select (fn [db id] {:db (assoc db :selected id)}))
(events/reg-event :tpl/delete (fn [db id] {:db (update db :ids #(filterv (partial not= id) %))}))

(defc row [id]
  [r   [:rows id]
   sel [:selected]
   cls (when (= sel id) "danger")]
  [:tr {:class cls}
   [:td.col-md-1 (:id r)]
   [:td.col-md-4 [:a {:on-click [:tpl/select id]} (:label r)]]
   [:td.col-md-1 [:a {:on-click [:tpl/delete id]} [:span.glyphicon.glyphicon-remove {:aria-hidden "true"}]]]
   [:td.col-md-6]])

(defc table [] [ids [:ids]]
  [:table.table.table-hover.table-striped.test-data
   [:tbody (for [id ids] ^{:key id} [row id])]])

(defn- rows-db [n]
  {:ids (vec (range 1 (inc n)))
   :rows (into {} (for [i (range 1 (inc n))] [i {:id i :label (str "row " i)}]))})

(defn- click! [^js el]
  (.dispatchEvent el (new (.-MouseEvent js/window) "click" #js {:bubbles true})))

(defn- all-nodes [^js el]
  (let [w (.createTreeWalker js/document el 0xFFFFFFFF)]
    (loop [acc []]
      (if-let [n (.nextNode w)] (recur (conj acc n)) acc))))

(deftest bench-row-renders-reuses-nodes-and-dispatches
  (reset! state/app-db (rows-db 3))
  (let [el (container)]
    (dom/mount! [table] el)
    (is (= (str "<table class=\"table table-hover table-striped test-data\"><tbody>"
                (apply str (for [i [1 2 3]]
                             (str "<tr><td class=\"col-md-1\">" i "</td>"
                                  "<td class=\"col-md-4\"><a>row " i "</a></td>"
                                  "<td class=\"col-md-1\"><a><span aria-hidden=\"true\" class=\"glyphicon glyphicon-remove\"></span></a></td>"
                                  "<td class=\"col-md-6\"></td></tr>")))
                "</tbody></table>")
           (.-innerHTML el)))
    (let [before (all-nodes el)
          tbody (.querySelector el "tbody")]
      (t/reset-renders! row table)
      (click! (.querySelector (.-firstChild tbody) "td.col-md-4 a"))
      (t/flush!)
      (is (= 1 (:selected @state/app-db)))
      (is (= 1 (t/renders row)))
      (is (= "danger" (.-className (.-firstChild tbody))))
      (events/dispatch-sync [:relabel 2 "two"])
      (is (= 2 (t/renders row)))
      (is (= 0 (t/renders table)))
      (is (= "two" (.-textContent (.querySelector (aget (.-children tbody) 1) "a"))))
      (events/dispatch-sync [:tpl/select 3])
      (is (= 4 (t/renders row)))
      (is (= ["" "" "danger"] (mapv #(.-className %) (.-children tbody))))
      (is (= before (all-nodes el)) "every element and text node reused")
      (click! (.querySelector (aget (.-children tbody) 1) "span"))
      (t/flush!)
      (is (= [1 3] (:ids @state/app-db)))
      (is (= ["1" "3"] (mapv #(.-textContent (.-firstChild %)) (.-children tbody)))))))

(deftest rows-are-cloned-not-built
  (reset! state/app-db (rows-db 1))
  (let [el (container)
        doc js/document
        orig (.-createElement doc)
        n (atom 0)]
    (dom/mount! [table] el)
    (set! (.-createElement doc) (fn [tag] (swap! n inc) (.call orig doc tag)))
    (try
      (events/dispatch-sync [:set :ids (vec (range 1 21))])
      (finally (js-delete doc "createElement")))
    (is (= 20 (.-length (.querySelectorAll el "tr"))))
    (is (= 0 @n))))

(deftest keyed-rows-move-with-their-nodes
  (reset! state/app-db (rows-db 5))
  (let [el (container)]
    (dom/mount! [table] el)
    (let [tbody (.querySelector el "tbody")
          [a b c d e] (vec (.-children tbody))]
      (t/reset-renders! row)
      (events/dispatch-sync [:set :ids [5 2 3 4 1]])
      (is (= [e b c d a] (vec (.-children tbody))))
      (is (= 0 (t/renders row)))
      (events/dispatch-sync [:set :ids [6 7]])
      (is (= ["" ""] (mapv #(.-textContent (.-firstChild %)) (.-children tbody))))
      (is (not-any? #{a b c d e} (vec (.-children tbody)))))))

(def ref-log (atom []))
(defn- logger [k] (fn [el] (swap! ref-log conj [k (some-> el .-tagName) (some-> el .-isConnected)])))
(def ref-in (logger :in))
(def ref-sp (logger :sp))

(defc reffy [] [a [:a]]
  [:div [:input {:ref ref-in}] (when a [:p [:span {:ref ref-sp} a]])])

(deftest refs-after-insertion-and-nil-on-unmount
  (reset! ref-log [])
  (reset! state/app-db {:a "x"})
  (let [el (container)]
    (dom/mount! [reffy] el)
    (is (= [[:in "INPUT" true] [:sp "SPAN" true]] @ref-log))
    (reset! ref-log [])
    (events/dispatch-sync [:set :a "y"])
    (is (= [] @ref-log) "a changed hole does not re-call refs")
    (events/dispatch-sync [:set :a nil])
    (is (= [[:sp nil nil]] @ref-log))
    (events/dispatch-sync [:set :a "z"])
    (reset! ref-log [])
    (dom/mount! [:p "other"] el)
    (is (= [[:in nil nil] [:sp nil nil]] @ref-log))))

(defc handlers [] [on? [:on?] n [:n]]
  [:div
   [:button#v {:on-click (when on? [:set :hit n])} "v"]
   [:button#f {:on-click #(events/dispatch [:set :fn-hit n])} "f"]])

(deftest handlers-delegate-and-follow-updates
  (reset! state/app-db {:on? false :n 1})
  (let [el (container)
        v #(.querySelector el "#v")
        f #(.querySelector el "#f")]
    (dom/mount! [handlers] el)
    (is (= #{"click"} (set (js/Array.from (.-__cuiT el)))))
    (click! (v))
    (click! (f))
    (t/flush!)
    (is (nil? (:hit @state/app-db)))
    (is (= 1 (:fn-hit @state/app-db)))
    (events/dispatch-sync [:set :on? true])
    (events/dispatch-sync [:set :n 2])
    (click! (v))
    (click! (f))
    (t/flush!)
    (is (= 2 (:hit @state/app-db)))
    (is (= 2 (:fn-hit @state/app-db)))
    (events/dispatch-sync [:set :on? false])
    (events/dispatch-sync [:set :hit nil])
    (click! (v))
    (t/flush!)
    (is (nil? (:hit @state/app-db)))))

(defc input-only [] [text [:text] other [:other]]
  [:label other [:input {:value text}]])

(deftest value-hole-compares-with-live-element
  (reset! state/app-db {:text "ab" :other 1})
  (let [el (container)]
    (dom/mount! [input-only] el)
    (let [i (.querySelector el "input")]
      (set! (.-value i) "typed")
      (events/dispatch-sync [:set :other 2])
      (is (= "ab" (.-value i)) "re-render resets to the db value, as uncompiled")
      (is (identical? i (.querySelector el "input"))))))

(defc boom [] [n [:n]] [:p {:title (str n)} (if (= n 2) (throw (js/Error. "nope")) n)])

(deftest compiled-body-throw-keeps-dom
  (reset! state/app-db {:n 1})
  (let [el (container)
        _ (dom/mount! [boom] el)
        logs (capture-errors (fn [_] (events/dispatch-sync [:set :n 2])))]
    (is (= "<p title=\"1\">1</p>" (.-innerHTML el)))
    (is (= ["hammer: render failed in boom"] (mapv first logs)))
    (events/dispatch-sync [:set :n 3])
    (is (= "<p title=\"3\">3</p>" (.-innerHTML el)))))

(defc counted [] [a [:a] b [:b]] [:p a])

(deftest compiled-body-render-gating
  (reset! state/app-db {:a 1 :b 1})
  (let [el (container)]
    (dom/mount! [counted] el)
    (t/reset-renders! counted)
    (events/dispatch-sync [:set :b 2])
    (is (= 0 (t/renders counted)))
    (events/dispatch-sync [:set :a 2])
    (is (= 1 (t/renders counted)))
    (is (= "<p>2</p>" (.-innerHTML el)))))

(defc keyed-root [k] [] ^{:key k} [:hr {:data-k k}])
(defc keyed-roots [] [ks [:ks]] [:div (for [k ks] ^{:key k} [:i k]) (for [k ks] [keyed-root k])])

(deftest key-on-compiled-root
  (reset! state/app-db {:ks [1 2 3]})
  (let [el (container)]
    (dom/mount! [keyed-roots] el)
    (let [is* (vec (.querySelectorAll el "i"))]
      (events/dispatch-sync [:set :ks [3 1 2]])
      (is (= [(is* 2) (is* 0) (is* 1)] (vec (.querySelectorAll el "i"))))
      (is (= ["3" "1" "2"] (mapv #(.getAttribute % "data-k") (.querySelectorAll el "hr")))))))

(deftest unmount-unsubscribes-regions
  (reset! state/app-db {:a [1 2] :b "h" :vals {1 "x" 2 "y" 7 "s" 99 "n"}})
  (let [el (container)
        before (.-refs state/paths)]
    (dom/mount! [nested] el)
    (is (= (+ before 2 4) (.-refs state/paths)))
    (events/dispatch-sync [:set :b nil])
    (is (= (+ before 2 3) (.-refs state/paths)))
    (dom/mount! [:p] el)
    (is (= before (.-refs state/paths)))))

;; component vectors in hiccup position compile to :comp vnodes

(events/reg-event :set-tag (fn [db t] {:db (assoc db :tag t)}))

(defc cc-leaf [x] [] [:b x])
(defc cc-dyn [t] [tag [:tag]]
  [:div [tag "x"] [cc-leaf t] (let [f cc-leaf] ^{:key 1} [f "y"])])
(defc cc-list [] [ks [:ks]] [:ul (for [k ks] ^{:key k} [cc-leaf k])])

(deftest component-vectors-compile-with-runtime-fallback
  (let [el (container)]
    (reset! state/app-db {:tag :i})
    (dom/mount! [cc-dyn "z"] el)
    (is (= "<div><i>x</i><b>z</b><b>y</b></div>" (.-innerHTML el)) "a symbol bound to a keyword stays a tag")
    (events/dispatch-sync [:set-tag :span])
    (is (= "<div><span>x</span><b>z</b><b>y</b></div>" (.-innerHTML el)))))

(deftest compiled-component-vnodes-keep-keys
  (let [el (container)]
    (reset! state/app-db {:ks ["a" "b" "c"]})
    (dom/mount! [cc-list] el)
    (let [[a b c] (vec (.. el -firstChild -children))]
      (events/dispatch-sync [:set :ks ["c" "a" "b"]])
      (is (= [c a b] (vec (.. el -firstChild -children))))
      (is (= "<ul><b>c</b><b>a</b><b>b</b></ul>" (.-innerHTML el))))))

;; ---- :key in the attrs map is the element's key, not an attribute

(defn- attr-keyed-hiccup [ks] [:ul (for [k ks] [:li {:key k :class "row"} k])])
(defc attr-keyed [] [ks [:ks]] [:ul (for [k ks] [:li {:key k :class "row"} k])])
;; a call in body position is not compiled: plain hiccup through normalize
(defc attr-keyed-runtime [] [ks [:ks]] (attr-keyed-hiccup ks))
(defc both-keys [] [ks [:ks]] [:ul (for [k ks] ^{:key (- k)} [:li {:key 0} k])])

(deftest attrs-key-moves-nodes-compiled-and-plain
  (doseq [[label view] [["compiled" attr-keyed] ["plain" attr-keyed-runtime]]]
    (reset! state/app-db {:ks [1 2 3]})
    (let [el (container)]
      (dom/mount! [view] el)
      (let [[a b c] (vec (.querySelectorAll el "li"))
            warns (t/expect-errors #(events/dispatch-sync [:set :ks [3 1 2]]))]
        (is (= [c a b] (vec (.querySelectorAll el "li"))) (str label ": moved, not re-rendered in place"))
        (is (= [] warns) (str label ": no duplicate/partial key warning"))
        (is (= "<ul><li class=\"row\">3</li><li class=\"row\">1</li><li class=\"row\">2</li></ul>"
               (.-innerHTML el))
            (str label ": no key attribute"))))))

(deftest metadata-key-wins-over-attrs-key
  (reset! state/app-db {:ks [1 2]})
  (let [el (container)]
    (dom/mount! [both-keys] el)
    (let [warns (t/expect-errors #(events/dispatch-sync [:set :ks [2 1]]))]
      (is (= [] warns) "every attrs :key is 0, so using it would warn about duplicates"))
    (is (= "<ul><li>2</li><li>1</li></ul>" (.-innerHTML el)))))

(defc string-attr-keyed [] [ks [:ks]] [:ul (for [k ks] [:li {:key k "data-x" "1"} k])])

(deftest attrs-key-in-a-map-with-string-keys
  (reset! state/app-db {:ks [1 2]})
  (let [el (container)]
    (dom/mount! [string-attr-keyed] el)
    (let [[a b] (vec (.querySelectorAll el "li"))]
      (is (= [] (t/expect-errors #(events/dispatch-sync [:set :ks [2 1]]))))
      (is (= [b a] (vec (.querySelectorAll el "li"))))
      (is (= "<ul><li data-x=\"1\">2</li><li data-x=\"1\">1</li></ul>" (.-innerHTML el))))))

;; ---- :style as a string; camelCase keys warn

(defboth string-style [s] [:p {:style s} "x"])

(deftest string-style-and-switching-to-a-map
  (let [el (check! string-style string-style-plain [:s]
                   [{:s "color: red"} {:s {:color "blue"}} {:s "margin: 1px"}
                    {:s nil} {:s "color: red"} {:s {:margin "2px"}}])]
    (is (= "<p style=\"margin: 2px;\">x</p>" (.-innerHTML el)) "the string's color is gone after the map")))

(deftest string-style-is-applied
  (reset! state/app-db {:s "color: red"})
  (let [el (container)]
    (dom/mount! [string-style] el)
    (is (= "red" (.. el -firstChild -style -color)))
    (events/dispatch-sync [:set :s {:margin "1px"}])
    (is (= ["" "1px"] [(.. el -firstChild -style -color) (.. el -firstChild -style -margin)]))
    (events/dispatch-sync [:set :s "padding: 3px"])
    (is (= ["" "3px"] [(.. el -firstChild -style -margin) (.. el -firstChild -style -padding)]))))

(defc camel-style [] [c [:c]] [:p {:style {:backgroundColor c :--myVar "1"}} "x"])

(deftest camel-case-style-keys-warn
  (reset! state/app-db {:c "red"})
  (let [warns (t/expect-errors #(dom/mount! [camel-style] (container)))]
    (is (= [{:level :warn :message "hammer: :style keys are CSS names, got :backgroundColor" :error nil}] warns)
        "custom properties (--x) keep their case")))

;; ---- <option> :value is always in the markup

(defboth options [c v] [:select {:value c} (for [o ["a" "b"]] ^{:key o} [:option {:value (if (= o "b") v o)} o])])

(deftest option-value-is-an-attribute
  (let [el (check! options options-plain [:c :v]
                   [{:c "a" :v "b"} {:c "b" :v "b"} {:c "b" :v "z"} {:c "a" :v nil}])]
    (is (= ["a" ""] (mapv #(.getAttribute % "value") (.querySelectorAll el "option")))
        "nil writes value=\"\", as for an input, so a placeholder option keeps the empty value"))
  (reset! state/app-db {:c "b" :v "b"})
  (let [el (container)]
    (dom/mount! [options] el)
    (is (= "<select><option value=\"a\">a</option><option value=\"b\">b</option></select>" (.-innerHTML el))
        "written even when the value equals the text")
    (is (= "b" (.. el -firstChild -value)) "the select still picks it")))

(defc nested-key [] [x [:x]] [:div [:span {:key x :title x} "a"]])

(deftest nested-attrs-key-is-not-an-attribute
  (reset! state/app-db {:x "7"})
  (let [el (container)]
    (dom/mount! [nested-key] el)
    (is (= "<div><span title=\"7\">a</span></div>" (.-innerHTML el)))
    (events/dispatch-sync [:set :x "8"])
    (is (= "<div><span title=\"8\">a</span></div>" (.-innerHTML el)))))

(defc placeholder [] [v [:v]] [:select {:value v} [:option {:value nil} "None"] [:option {:value "a"} "A"]])

(deftest placeholder-option-keeps-the-empty-value
  (reset! state/app-db {:v ""})
  (let [el (container)]
    (dom/mount! [placeholder] el)
    (is (= "" (.. el -firstChild -value)))
    (is (= 0 (.. el -firstChild -selectedIndex)))))

;; ---- enumerated attributes take "true"/"false", not presence

(defboth enumerated [d h] [:div {:draggable d :aria-expanded d :aria-hidden h :spellcheck h
                                  :contenteditable d :disabled d :data-flag d :writingsuggestions h} "x"])

(deftest enumerated-attrs-write-true-and-false
  (let [el (check! enumerated enumerated-plain [:d :h]
                   [{:d true :h false} {:d false :h true} {:d nil :h nil} {:d true :h false}])]
    (is (= {"draggable" "true" "aria-expanded" "true" "aria-hidden" "false" "spellcheck" "false"
            "contenteditable" "true" "disabled" "" "data-flag" "" "writingsuggestions" "false"}
           (into {} (map (fn [^js a] [(.-name a) (.-value a)])) (js/Array.from (.. el -firstChild -attributes))))
        "boolean attributes like disabled keep presence semantics"))
  (events/set-db! {:d false :h true})
  (t/flush!)
  (let [el (container)]
    (dom/mount! [enumerated] el)
    (is (= {"draggable" "false" "aria-expanded" "false" "aria-hidden" "true" "spellcheck" "true"
            "contenteditable" "false" "writingsuggestions" "true"}
           (into {} (map (fn [^js a] [(.-name a) (.-value a)])) (js/Array.from (.. el -firstChild -attributes))))
        "false is written for enumerated attributes, removed for the others")))

(defc static-drag [] [] [:li {:draggable true} "x"])

(deftest static-enumerated-attr
  (let [el (container)]
    (dom/mount! [static-drag] el)
    (is (= "<li draggable=\"true\">x</li>" (.-innerHTML el)))))

;; ---- compiled `for`: a loop into an array, with for's semantics

(defboth for-forms [a b m]
  [:div
   [:ul (for [x a :let [y (* 2 x)] :when (odd? x) :while (< x 6)] [:li y])]
   [:ul (for [x a z [:p :q]] ^{:key [x z]} [:li x (name z)])]
   [:ul (for [[k {:keys [v]}] b] ^{:key k} [:li k v])]
   [:p "n" (for [x a] (when (odd? x) x)) "m" (for [x a] (for [y [x x]] [:i y]))]
   [:div m (for [x a] [:u x])]])

(deftest for-forms-match
  (check! for-forms for-forms-plain [:a :b :m]
          [{:a [1 2 3] :b {:x {:v 1}}} {:a [3 2 1 7 5] :b (sorted-map :x {:v 2} :y {:v 3})} {:a nil :b nil}
           {:a (range 5) :b [[:z {:v 0}]]} {:a #js [1 2] :b nil :m {:title "attrs"}} {:a #{4} :b {}} {:a '(9) :b {:x {:v 1}}}]
          false)) ; the :m map renders its template as plain hiccup

(defc for-boom [] [ks [:ks]] [:div [:h1 (count ks)] [:ul (for [k ks] [:li (if (= k 3) (throw (js/Error. "nope")) k)])]])

(deftest for-item-throw-keeps-the-whole-dom
  (reset! state/app-db {:ks [1 2]})
  (let [el (container)]
    (dom/mount! [for-boom] el)
    (is (= 1 (count (t/expect-errors #(events/dispatch-sync [:set :ks [1 2 3]])))))
    (is (= "<div><h1>2</h1><ul><li>1</li><li>2</li></ul></div>" (.-innerHTML el)) "nothing half-patched")
    (events/dispatch-sync [:set :ks [4]])
    (is (= "<div><h1>1</h1><ul><li>4</li></ul></div>" (.-innerHTML el)))))

;; ---- literal :style maps: a hole per dynamic property

(defc split-style [] [a [:a] b [:b]]
  [:div {:style {:color "red" :margin a :margin-left "3px" :padding-top b}}
   [:p {:style {:top a :left "1px" :right "1px" :bottom "1px" :width "1px" :height "1px" :color "red"
                :margin "1px" :padding-top b}} "nine keys"]])

(deftest split-style-updates
  (reset! state/app-db {:a "1px" :b "2px"})
  (let [el (container)
        css (fn [sel p] (.getPropertyValue (.-style (.querySelector el sel)) p))]
    (dom/mount! [split-style] el)
    (doseq [[a b pad] [["1px" "2px" "2px"] ["4px" nil ""] [nil "2px" "2px"] [nil nil ""] ["5px" 0 "0px"]]]
      (events/dispatch-sync [:set :a a])
      (events/dispatch-sync [:set :b b])
      (is (= ["red" pad (or a "") "red" pad (or a "") "1px"]
             [(css "div" "color") (css "div" "padding-top") (css "div" "margin-right")
              (css "p" "color") (css "p" "padding-top") (css "p" "top") (css "p" "left")])))))

(deftest split-style-keeps-source-order
  (reset! state/app-db {:a "1px" :b nil})
  (let [el (container)]
    (dom/mount! [split-style] el)
    (is (= "3px" (.. el -firstChild -style -marginLeft)) "a later literal overrides an earlier dynamic shorthand")
    (events/dispatch-sync [:set :a "5px"])
    (is (= "5px" (.. el -firstChild -style -marginLeft)) "an update writes only the property that changed")))

;; ---- keyed lists whose kids stay in order

(defc kept-leaf [k t] [] [:li (str k) "-" t])
(defc kept [] [ks [:ks] t [:t]] [:ul (for [k ks] ^{:key k} [kept-leaf k t])])

(deftest kept-keys-reuse-nodes
  (doseq [mk [identity str #(vector :k %)]]        ; js/Map keys and persistent-map keys
    (reset! state/app-db {:ks (mapv mk (range 6)) :t 0})
    (let [el (container)
          lis #(vec (.querySelectorAll el "li"))
          go! (fn [ks t] (events/dispatch-sync [:set :t t]) (events/dispatch-sync [:set :ks (mapv mk ks)]))
          txt (fn [ks t] (mapv #(str (mk %) "-" t) ks))]
      (dom/mount! [kept] el)
      (go! (range 6) 1)                            ; the keys are known unique from here on
      (let [before (lis)]
        (doseq [[ks t] [[(range 6) 2] [[0 1 4 5] 3] [[1 4 5] 3] [[1 4] 4] [[1 4 9] 4] [[9 1] 5] [[9] 6] [[] 6] [[1 2] 7]]]
          (go! ks t)
          (is (= (txt ks t) (mapv #(.-textContent %) (lis))) (pr-str ks))
          (when (= ks [1 4]) (is (= [(before 1) (before 4)] (lis)) "same nodes")))))))

(deftest duplicate-keys-still-warn-after-unique-ones
  (reset! state/app-db {:ks [1 2 3] :t 0})
  (let [el (container)]
    (dom/mount! [kept] el)
    (events/dispatch-sync [:set :t 1])
    (is (= [:warn] (mapv :level (t/expect-errors #(events/dispatch-sync [:set :ks [1 1]])))))
    (is (= "1-11-1" (.-textContent el)))
    (events/dispatch-sync [:set :ks [1 2]])
    (is (= "1-12-1" (.-textContent el)))))

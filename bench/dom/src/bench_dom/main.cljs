(ns bench-dom.main
  "DOM benchmark app, driven by bench/dom/run.mjs through window.names/prep/reset/go.
  It must also compile against older hammer versions (run.mjs --ref)."
  (:require [hammer.core :refer [defc reg-event dispatch-sync mount! is?]]))

;; ---- components

(defn append [db n]
  (let [start (:next-id db) ids (range start (+ start n))]
    (-> db (assoc :next-id (+ start n))
        (update :ids into ids)
        (update :rows into (map (fn [id] [id {:id id :label (str "label " id)}])) ids))))
(reg-event :set (fn [_ db] {:db db}))
(reg-event :bump (fn [db i] {:db (update-in db [:vals i] inc)}))

(defc row [id]
  [r [:rows id] sel? (is? [:selected] id) cls (when sel? "danger")]
  [:tr {:class cls}
   [:td.col-md-1 (:id r)]
   [:td.col-md-4 [:a {:on-click [:select id]} (:label r)]]
   [:td.col-md-1 [:a {:on-click [:delete id]} [:span.glyphicon.glyphicon-remove {:aria-hidden "true"}]]]
   [:td.col-md-6]])
(defc table [] [ids [:ids]]
  [:table.table.table-hover [:tbody (for [id ids] ^{:key id} [row id])]])
(defc prop-row [r i] [] [:li {:class (when (odd? i) "odd") :title (:label r)} (:label r)])
(defc prop-list [] [rows [:rows] ids [:ids] t [:tick]]
  [:ul {:data-t t} (map-indexed (fn [i id] ^{:key id} [prop-row (get rows id) i]) ids)])
;; plain hiccup from a helper fn: not compiled to a template
(defn plain-item [r t]
  ^{:key (:id r)}
  [(if (nil? r) :p :li.item.big) {:class (when (odd? (+ t (:id r))) "odd") :style {:color "red" :width (str t "px")} :data-id (:id r) :on-click [:x (:id r)]}
   [:b (:label r)] [:i t]])
(defn plain-items [rows ids t] (mapv #(plain-item (get rows %) t) ids))
(defc plain-list [] [rows [:rows] ids [:ids] t [:tick]]
  [:ul (seq (plain-items rows ids t))])
;; items inline in `for`
(defc tpl-list [] [rows [:rows] ids [:ids] t [:tick]]
  [:ul (for [id ids] (let [r (get rows id)]
     [:li {:key id :class ["a" (when (odd? (+ t id)) "odd")] :style {:color "red" :width (str t "px")} :on-click [:x id]}
       [:b (:label r)] [:i t]]))])
(defc cell [i] [v [:vals i] hot? (is? [:hot] i)]
  [:div.cell {:style {:width "10px" :height (str v "px") :background-color (if hot? "red" "blue")} :class ["c" (when hot? "hot")]}
   (if (odd? v) [:b v] [:i v])])
(defc dash [] [n [:n]] [:div (for [i (range n)] ^{:key i} [cell i])])


;; ---- scenarios

(def el (js/document.getElementById "main"))
(def comps {"table" table "prop" prop-list "plain" plain-list "tpl" tpl-list "dash" dash})
(def e0 {:ids [] :rows {} :next-id 1 :tick 0})
(def db1k (append e0 1000))
(def db2k (append db1k 1000))
(def db10k (append e0 10000))
(def db-other (append (assoc e0 :next-id 5001) 1000))
(def db-upd (update db1k :rows (fn [rows] (reduce (fn [m id] (update-in m [id :label] str " !!!")) rows (take-nth 10 (:ids db1k))))))
(def db-swap (update db1k :ids (fn [ids] (assoc ids 1 (ids 998) 998 (ids 1)))))
(def db-del (-> db1k (update :ids (fn [ids] (into [] (remove #(= 500 %)) ids))) (update :rows dissoc 500)))
(def db-rev (update db1k :ids (comp vec reverse)))
(def dash0 {:n 0 :vals {} :hot nil})
(def dash1 {:n 1000 :hot 3 :vals (into {} (map (fn [i] [i (mod i 50)])) (range 1000))})
(def dash2 (assoc dash1 :hot 4 :vals (into {} (map (fn [i] [i (inc (mod i 50))])) (range 1000))))
(def tick1 (assoc db1k :tick 1))

;; name -> [component, db before, db after (or :events)]
(def scenarios
  {"create1k" ["table" e0 db1k] "replace1k" ["table" db-other db1k] "create10k" ["table" e0 db10k]
   "append1k" ["table" db1k db2k] "clear1k" ["table" db1k e0]
   "update10th" ["table" db1k db-upd] "select" ["table" db1k (assoc db1k :selected 5)]
   "swap" ["table" db1k db-swap] "remove" ["table" db1k db-del] "reverse" ["table" db1k db-rev]
   "prop-tick" ["prop" db1k tick1] "prop-create" ["prop" e0 db1k]
   "plain-create" ["plain" e0 db1k] "plain-tick" ["plain" db1k tick1]
   "tpl-create" ["tpl" e0 db1k] "tpl-tick" ["tpl" db1k tick1] "tpl-remove" ["tpl" db1k db-del]
   "dash-create" ["dash" dash0 dash1] "dash-all" ["dash" dash1 dash2] "events200" ["dash" dash1 :events]})

(defn ^:export main []
  (set! (.-names js/window) (clj->js (keys scenarios)))
  (set! (.-prep js/window) (fn [nm] (let [[c from _] (scenarios nm)] (mount! [(comps c)] el from))))
  (set! (.-reset js/window) (fn [nm] (dispatch-sync [:set (second (scenarios nm))])))
  (set! (.-go js/window) (fn [nm] (let [to (nth (scenarios nm) 2)]
                                    (if (= to :events)
                                      (dotimes [i 200] (dispatch-sync [:bump i]))
                                      (dispatch-sync [:set to]))))))

(ns argus.roster)

(def roles ["All" "Solo" "Jungle" "Mid" "Carry" "Support"])

;; Row-major portrait order in gods.png. Roles from https://wiki.smite2.com/w/Gods_%28SMITE_2%29
(def gods [
    ["Achilles" "Solo" "Jungle"] ["Agni" "Mid"] ["Ah Puch" "Mid"]
    ["Aladdin" "Jungle"] ["Amaterasu" "Solo"] ["Anhur" "Carry"]
    ["Anubis" "Mid"] ["Aphrodite" "Mid" "Support"] ["Apollo" "Carry"]
    ["Ares" "Support"] ["Artemis" "Carry"] ["Artio" "Solo" "Support"]
    ["Athena" "Support"] ["Atlas" "Support"] ["Awilix" "Jungle"]
    ["Bacchus" "Support"] ["Baron Samedi" "Mid" "Support"] ["Bastet" "Jungle"]
    ["Bellona" "Solo"] ["Cabrakan" "Solo" "Support"] ["Cerberus" "Solo" "Support"]
    ["Cernunnos" "Carry" "Jungle"] ["Chaac" "Solo"] ["Charon" "Support"]
    ["Chiron" "Carry"] ["Chronos" "Mid" "Carry"] ["Cu Chulainn" "Solo"]
    ["Cupid" "Carry"] ["Da Ji" "Jungle"] ["Danzaburou" "Carry"]
    ["Discordia" "Mid"] ["Eset" "Mid"] ["Fenrir" "Jungle"]
    ["Ganesha" "Support"] ["Geb" "Support" "Carry"] ["Gilgamesh" "Solo" "Jungle"]
    ["Guan Yu" "Solo" "Support"] ["Hachiman" "Carry"] ["Hades" "Solo"]
    ["Hecate" "Mid"] ["Heimdallr" "Carry"] ["Hel" "Mid" "Support"]
    ["Hercules" "Solo"] ["Horus" "Support" "Solo"] ["Hou Yi" "Carry"]
    ["Hua Mulan" "Solo"] ["Hun Batz" "Jungle"] ["Ishtar" "Carry"]
    ["Ix Chel" "Mid" "Support"] ["Izanami" "Carry"] ["Janus" "Mid"]
    ["Jing Wei" "Carry"] ["Jormungandr" "Solo" "Support"] ["Kali" "Jungle"]
    ["Khepri" "Support"] ["Kukulkan" "Mid"] ["Kumbhakarna" "Support"]
    ["Kuzenbo" "Support"] ["Loki" "Jungle"] ["Maman Brigitte" "Jungle"]
    ["Medusa" "Carry"] ["Mercury" "Jungle"] ["Merlin" "Mid"]
    ["Mordred" "Solo" "Jungle"] ["Morgan Le Fay" "Mid"] ["Ne Zha" "Jungle"]
    ["Neith" "Carry" "Mid"] ["Nemesis" "Jungle"] ["Nike" "Solo"]
    ["Nox" "Mid" "Support"] ["Nu Wa" "Mid"] ["Nut" "Carry" "Mid"]
    ["Odin" "Solo" "Jungle"] ["Osiris" "Solo"] ["Pele" "Jungle"]
    ["Poseidon" "Mid"] ["Princess Bari" "Carry" "Mid"] ["Ra" "Mid"]
    ["Rama" "Carry"] ["Ratatoskr" "Jungle"] ["Ravana" "Jungle"]
    ["Scylla" "Mid"] ["Sobek" "Support"] ["Sol" "Mid" "Carry"]
    ["Sun Wukong" "Solo"] ["Susano" "Jungle"] ["Sylvanus" "Support"]
    ["Thanatos" "Jungle"] ["The Morrigan" "Mid"] ["Thor" "Jungle" "Solo"]
    ["Tsukuyomi" "Jungle"] ["Ullr" "Carry"] ["Vulcan" "Mid"]
    ["Xbalanque" "Carry"] ["Xing Tian" "Support" "Solo"] ["Yemoja" "Support"]
    ["Ymir" "Support"] ["Zeus" "Mid"]
  ])

(defn position [i]
  (str (* 100 (/ (mod i 10) 9.0)) "% " (* 100 (/ (quot i 10) 9.0)) "%"))

# PROGRES — unde am rămas

Ultima actualizare: 26.11.2026

## Decizii
- Utilizatorul vrea AI-ul **pe telefon, fără ADB și fără PC** → aplicație Android nativă (Kotlin, fără biblioteci externe).
  - Ochi: MediaProjection. Mâini: AccessibilityService (dispatchGesture). Panou plutitor: TYPE_ACCESSIBILITY_OVERLAY.
- Compilarea se face prin **GitHub Actions**, pentru că spațiul de lucru Claude nu are acces la serverele Google/Maven.
  APK-ul apare în Releases. Cheia de semnare `android/app/agent-debug.keystore` e fixă, ca actualizările să se instaleze peste versiunea veche.
- Versiunea Python (ADB, PC) e în `pc/`: 17 teste trec. E păstrată ca laborator.

## ✅ Gata
- Versiunea PC v0.1 (`pc/`).
- Codul aplicației Android v0.2 (`android/`): captură, gesturi, panou plutitor, 3 strategii, memorie, interfață.

## 🎯 Joc-țintă: Count Masters (build-2, v0.3.0)
- Strategia `count_masters` (brain/CountMastersStrategy.kt), aleasă automat după numele jocului.
- Deget ținut apăsat (gesturi continue), citirea porților/mărimii cu ML Kit, ocolirea cilindrilor mov și a ferăstraielor,
  bonus „TAP TO CHOOSE” (săgeata pe verde-închis), butoane NEXT LEVEL / CONTINUE / NO THANKS.
- Culorile au fost calibrate pe 8 capturi reale (1080×2340, Samsung).
- De verificat pe telefon: ține degetul? mulțimea se mișcă? citește porțile (vezi AI THINKING: „Porți: x5→… ⇒ aleg …”)?

## 🔁 Auto-îmbunătățire (build-3, v0.4.0)
- Cutia neagră (core/FlightRecorder.kt): la lovituri / game over / ecran negru / erori / sfârșit de sesiune salvează
  planșă cu ultimele cadre + jurnalul AI și le urcă pe GitHub, ramura `reports`, dosarul `reports/<data>_<tip>/`.
  Necesită ca utilizatorul să pună în aplicație un token GitHub fine-grained (doar acest repo, Contents RW).
- Count Masters se auto-reglează: marjă de ocolire + distanța de privire înainte cresc după fiecare „lovitură”
  (armata scade lângă un obstacol, fără inamici sau poartă de scădere în apropiere) și scad ușor după niveluri reușite.
- Ciocane detectate (metal gri, nu stâlpi subțiri); ecran negru >4 s => BACK.
- PENTRU CLAUDE: analizează rapoartele cu `git fetch origin reports` sau `gh api repos/alex804-tech/ai-mobile-gaming-agent/contents/reports?ref=reports`.

## ⏳ În lucru / de verificat
- [x] Prima compilare pe GitHub Actions: reușită (build-1, APK ~0,9 MB). Repo: github.com/alex804-tech/ai-mobile-gaming-agent
- [x] Utilizatorul a instalat APK-ul: accesibilitate ✓ (Samsung: „Permite setări restricționate”), atingerile merg.
- [ ] Ce 2-3 jocuri vrea utilizatorul să joace AI-ul.

## 🔜 Următorii pași
1. Profile per joc în aplicație (culori pentru Color Target, obiectiv, sfaturi), editabile din interfață.
2. Recunoașterea butoanelor după poză (template matching) + citirea scorului (OCR cu ML Kit).
3. Strategie hibridă: Claude face planul, viziunea rapidă execută (pentru jocuri de reflex).
4. Învățare din demonstrații: înregistrăm cum joci tu → AI-ul te imită.
5. Model mic pe telefon (TensorFlow Lite) pentru jocurile alese.


## 2026-11-28 — MARIX v0.5.0 (build-12)
- MarixCoreTest: 4/4 trec. Meniu: 4 acțiuni → 1 după învățare. Temporizare: 76 → 96 diamante/nivel,
  regulă învățată „GET DOAR CÂND elementul mobil e în poziția 4/6 ↓”.
- Fix: MARIX observă elementul mobil până la 1.5 s înainte de prima atingere (altfel nu învăța momentul).
- Următorul pas: comanda 028_marix (instalare + sesiune scurtă 25 s) — telefonul era deconectat de la USB.

## 2026-11-28 — MARIX 0.5.3 pe telefon (sesiunea 032)
- Bucla „apasă titlul LEVEL COMPLETED” (950+ apăsări) avea cauza: victoria vizibilă pe ecran dădea +2 la fiecare acțiune.
  Fix: outcome premiat doar când APARE după acțiune; numere stabile 2 cadre; identitate ecran după text; plictiseală.
- Pe telefon, cu memoria veche păstrată: după 2 apăsări Q a scăzut 1,90 → 1,11 și MARIX a încercat singur „NEXT LEVEL”;
  pe „LEVEL FAILED” a ales singur „TRY AGAIN”.
- Rămas: ecranele de tranziție fără text (luptă/final) creează multe noduri vizuale noi („ecran 30…49”) — de tratat ca joc.
- Instalare: APK cu versiune în nume (AI-Gaming-Agent-053.apk) + `adb wait-for-device`; sesiunile se termină cu `stop`.

## 2026-11-29 — MARIX 0.6–0.7: fără reguli de joc scrise de mână
Strategia implicită e acum `marix` (MarixStrategy), pentru orice joc. Count Masters nu mai are creier dedicat
(`count_masters` rămâne doar pentru comparație). Module (pure Kotlin, testate în CI):
- **MarixSelf** — „cine sunt eu”: corelează poziția degetului cu centrul fiecărei (nuanță 15° × bandă) din ecran;
  bâlbâială motorie (deget sinusoidal) când nu știe; curiozitate: pune singur degetul când nu e niciun mesaj (max 1/8 s).
  Schimbă „eu” doar la corelație cu +0,25 mai mare. Memorie SELF3.
- **MarixRunner** — control continuu: semne (simbol+număr) învățate prin ipoteze concurente cu Occam
  (adună/scade/înmulțește/împarte/nimic/liber), doar din treceri curate; lucruri (culoare 30°) învățate prin
  regresie ridge pe atingeri+durată de contact cu întârzieri 0–0,6 s; viteze învățate; plan pe 13 poziții cu model
  cinematic, bonus doar „bine înăuntru”, pericol la atingere; explorare doar printre variante sigure; bandit pe orizont.
  Memorie RUN5.
- **MarixVision** — HSV, statistici nuanțe pe benzi, „eu”, lucruri, paletă, `parseSign`.
- **MarixCore** — meniuri (neschimbat) + identitate după paletă pentru ecranele fără text.
- Motor: anti-alunecare (ține cont de mișcarea trimisă dar nevăzută, 250 ms), câștig limitat 0,6–2.
Teste: MarixRunnerTest (joc de alergare simulat cu reguli ascunse): ultimele 20 niveluri ln(armată)=4,0 vs fără memorie 1,8
vs întâmplare 1,95; semnele învățate exact. Simulator rapid în Python (în afara repo-ului) folosit pentru reglaje.
Telefon (sesiunea 040, v0.7.3): corp redescoperit în câteva secunde, 4 partide / 3 victorii în 40 s.
Sesiunile de test: `NNN_marix.cmd.txt` în punte (instalare APK cu versiune în nume, strategy:marix, 40–60 s, stop la final).

## 2026-11-29 (după-amiază) — v0.7.4 → v0.9.1
- Semne: ipoteze concurente cu Occam (adună/scade/înmulțește/împarte/nimic/liber); poarta trecută se identifică
  ÎN MOMENTUL schimbării numărului (rândul de semne ajuns la mine, cel mai apropiat pe orizontală). Text plutitor
  („+40” după poartă) ignorat: semnul trebuie să fi venit de departe spre mine.
- Lucruri: regresie ridge pe atingere + durată, întârzieri 0–0,6 s; obiecte gri (mai închise decât drumul) = „g0”.
- Numărul meu: doar cifre într-o bulă de CULOAREA MEA (altfel citea numărul dușmanului în lupte).
- Corp: se învață doar fără meniu/mesaj pe ecran (pe insulă degetul mută camera); se schimbă doar dacă culoarea mea
  dispare ≥30 cadre; respinge mutarea camerei (>35% din pixeli corelați).
- Meniuri: BACK, colțurile ecranului, colțul ferestrelor (butoane „X”), amprenta formei 4×4+culoare pentru obiecte.
- MarixGeneral (games/_marix_general.json): experiență comună tuturor jocurilor pe „concepte” (text buton, formă,
  colț fereastră…) → prior pentru ecrane/jocuri noi. Test: joc nou, 1 apăsare cu experiență vs 5 fără.
- KnowledgeVault: copie automată Download/MARIX/marix-cunostinte.json (la 3 min + la oprire), export/import din UI
  (card „💾 MEMORIA MARIX”), backup Google doar pentru files/games/. Laptop: puntea salvează la fiecare sesiune.
- Memorii resetate în timpul dezvoltării (date contaminate): RUN8, SELF6. Meniurile păstrate.
- Telefon: v0.8.x a câștigat niveluri (inclusiv boss + scara bonus), a trecut de insulă și de fereastra „rate us”.
- Problemă hardware: cablul USB se deconectează des; sesiunea 052 pregătită (out: 052_*), de rulat când e stabil.
- Următorii pași: recunoaștere de formă mai bogată (eventual rețea mică antrenată pe GPU-ul laptopului),
  transfer și pentru semne/lucruri între jocuri, jocul Defold, seif pe server (GitHub).

## 2026-11-29 15:30 — v0.9.2 „îndoială” (autoverificare)
- Poarta aleasă e verificată: dacă modelul ei (≥5 exemple) nu explică schimbarea (eroare ln>0,4) și alt semn din rând
  o explică (<0,25) → corectează; dacă nimic nu o explică → NU învață (contor `doubts`, în rezumat).
- Regresia lucrurilor respinge observațiile absurde: reziduu² > max(9·varianța obișnuită, 0,64).
- Sesiunea 052 (v0.9.1, cablu stabil): 3 partide / 1 victorie în 60 s; seif 117 KB salvat pe laptop (052_*.json).
- Probleme deschise: „X” încă învățat ca adunare pe telefon (OCR citește greșit cifre, ex. „+30” pentru „+80”);
  dușmanii roșii apăreau „buni” (de verificat cu v0.9.2); două tipuri numite „violet” (c8/c9) — nume de culoare.
- Coada punții: 053_marix.cmd.txt pregătit în outputs (instalează AI-Gaming-Agent-092.apk, 60 s, copii numerotate).
- Utilizatorul vrea: rapoarte la 10–15 min, sesiuni scurte, memoria păstrată (nu mai reseta fără motiv serios),
  apoi joc Defold, „învață să învețe”, seif pe server, eventual rețea neuronală antrenată pe GPU-ul laptopului (RTX 5050).
- v0.9.3: detector „nu se întâmplă nimic” — dacă în modul control scena nu se mișcă (Vision.diff<0,04) 2,5 s,
  controlul e blocat 6 s și MarixCore încearcă să apese (bug: pe BOSS DEFEATED diamantul turcoaz era luat drept „eu”).
  Utilizatorul îl lasă pornit singur pe telefon (AUTO PLAY), poate șterge datele jocului (nivelul 1) — test de memorie.

## 2026-11-29 seara — v1.0.0 → v1.1.4: Biblioteca MARIX + „eu” mai sigur
- Biblioteca: assets/books/general.txt + count_masters.txt (format text: CARTE, TIP, PACHET, CUVINTE, DESCRIERE,
  SEMN x = înmulțește, BUTON BUN/RĂU, PRUDENT, PIERDEREA DOARE 1.5, FEREASTRĂ, EU: număr deasupra). MarixBook.kt.
  Efecte: ipoteza semnului din carte (+0,3 avantaj, pornire fără exemple), butoane ±, colț fereastră +0,3,
  lucruri necunoscute = prudență (-0,15 până la ~2 s de contact), pierderile ×lossAversion la plan.
  Test: primele niveluri cu carte 3,51 vs fără 2,68.
- Cauza „nu învață obstacolele”: „eu” greșit / numărul necitit => totul „inofensiv”. Reparat:
  test de sănătate (fără număr 15 s în control => self.forget), schimbarea corpului doar după 150 cadre absent,
  „eu din carte” (cea mai de jos mulțime cu număr în bulă colorată deasupra, de 2 ori la rând, în joc, confirmat de
  corelație), numărul chiar deasupra mea e al meu indiferent de culoarea bulei (skinul s-a schimbat în verde!),
  findSelf caută de la 0,3h în jos (nu doar banda). Rezultat: 32 citiri de număr/min (înainte 2), porți corecte.
- Reset RUN9/SELF7 (date învățate „orbește”). v1.1.4 instalat și lăsat pornit (AUTO PLAY) prin 061_install.
- De urmărit: roșu încă „inofensiv” (țepi roșii + dușmani roșii) — ar trebui să apară ca pericol cu citirile bune;
  rampa / combinații (rampă→țepi) și răsplata de la finalul nivelului (învățare pe tot nivelul) — nefăcute.
- v1.2.0: sloturile de învățare folosesc numărul doar dacă a fost citit proaspăt (lupte: bula acoperită);
  LAGS=5 (cauze până la 1,5 s: rampă→țepi); RUN10. Telefon ~3 min: 9 partide/4 victorii, 71 citiri, „+” adună (13),
  „X” înmulțește, roșu PERICOL 17%, gri PERICOL 18%, îndoiala corectează porți.
- v1.2.1: îndoiala folosește ipoteza din carte când semnul are <5 exemple. v1.2.2: reguli cu „(puține date)”.

## 2026-11-29 seara — v1.3.0 → v1.3.4: nerăbdare, mod ATTACK, margini, fundal ≠ „eu”
- v1.3.1 nerăbdare: dacă MARIX n-a acționat de 6 s, nu mai așteaptă (numărătoare, mișcare, moment) — acționează.
- v1.3.2 mod ATTACK: „eu din carte” e adoptat și când nu m-am mai văzut 4 s (altă culoare / alt mod);
  candidat nou „glisează în sus” (SWIPE_UP). Înregistrarea mx33: ~6 niveluri în 50 s, „+40/+60” corecte,
  roșu/roz evitat, dar cădea de pe MARGINEA drumului (mergea la 92%).
- v1.3.3: cartea Count Masters are `MARGINI: periculoase` (MarixBook.edgesDangerous) → planul penalizează
  |x−0,5|>0,28 (stă spre mijloc dacă pe margine nu e ceva bun).
- v1.3.4 (bug văzut în mx34): pe insulă (BUILD 310/350) MARIX a stat blocat ~3 min — marea/iarba aveau culoarea
  „mea”, intra în „control”, iar MarixCore primea „am ajuns în joc” (+1) pentru „ține apăsat” (Q=0,89, 31×).
  Reparat: findSelf respinge pete de la margine la margine (>0,85w) sau >22% din ecran; „în joc” se raportează
  la MarixCore doar după 2 s de control ȘI cu scena în mișcare (<0,8 s). Q-ul greșit se dezvață singur.
- Reguli învățate pe telefon (1.3.3): „+” adună (40 treceri), „X” înmulțește (27), roz/albastru PERICOL,
  „CÂND BUILD → colțul stânga-sus” (săgeata înapoi), „LEVEL FAILED → atinge ecranul”.
- Deschise: rampa/combinații, răsplata la final de nivel, temporizări false pe sclipirea butoanelor.
- v1.3.5: identitatea ecranelor tolerantă la OCR (MAX/MAY/MAYY/AMAY creau ~20 de noduri „BUILD”):
  fuzzyJaccard (cuvinte ≥3 litere la distanță de editare 1) + același titlu și imagine (vis ≥0,85) => +0,15;
  așteptarea „numărătorii” cel mult 2,5 s de la ultima acțiune. Rezultat: iese de pe insulă, 9 partide/6 victorii în ~3 min.
- v1.3.6: re-apucarea degetului — la marginea ecranului (≤6%/≥94%) cu eroare în aceeași direcție: Release, apoi Hold
  la mijloc; regripOffset ține mișcarea continuă pentru MarixSelf.
- v1.3.7: îndoiala în regresia lucrurilor: creșteri neașteptate ignorate; PIERDERI mari în contact luate cu greutate
  limitată (Huber: pred − max(3·σ, 0,8)) — înainte erau aruncate și MARIX nu se mai putea răzgândi.
  Test changesItsMindWhenSomethingBecomesDeadly (atingeri 8 → 3 după răzgândire). Nivelul 146 pe telefon.
- PROBLEMĂ DESCHISĂ (următorul pas): pe telefon TOATE lucrurile ies „inofensiv” (gri 72 s, roșu 72 s, turcoaz 66 s de
  contact). Bănuială: lucruri aproape mereu „în contact” (drum gri, panouri turcoaz, turnuri) se comportă ca un termen
  constant și înghit pierderile; de adăugat un termen liber (intercept) în regresie și/sau contact doar pentru pete mici
  care vin spre mine; poarta „+25: 160 → 130” acceptată greșit (eroare 0,35 < 0,4 — pragul ar trebui să țină cont de semnul schimbării).

## 2026-11-30 dimineața — v1.4.0 (formă + număr) → v1.4.3
- Noaptea (1.4.0/1.4.1 „episoade de contact”): 184 partide / 63 victorii, nivel 244; roșu PERICOL 44%, mov 62%, gri 52%.
- Lucrurile au acum tip = culoare + „l” (lat: bw ≥ 3·bh) + „n” (un număr care nu e al meu chiar deasupra; marcajul
  ține 1,2 s cât coboară). MAXT 14 → 24, export RUN11; RUN10 se MUTĂ în noua așezare (nu se șterge) — test oldMemoryIsMigratedNotLost.
- 1.4.3: un subtip nou („roșu cu număr”) pornește de la efectul culorii de bază (min(bază, −0,15)) până are date proprii.
- ATENȚIE punte: commit_files a scris o dată un fișier vechi cu același nume (140.apk) => folosește mereu nume NOI
  (142b, 143c) și verifică mărimea în apk\ înainte de comandă.
- mx42 (1.4.3): 2 niveluri câștigate în 50 s, fără LEVEL FAILED, armată până la 320.

## 2026-11-30 prânz — v1.5.x: SALA DE ANTRENAMENT
- marix/gym/CrowdSim.kt: Count Masters simulat (porți +/x/−/÷, țepi c0, ziduri c8l, bare c10l, ciocane g0, ferăstraie c6+0,
  dușmani c0n cu număr, rampe c2), același format de observație ca jocul real; seed => nivel identic; trepte 0..4.
- marix/gym/MarixGym.kt: programa (repetă nivelul până e „curat” ≤5% pierderi, max 4; 3 curate la rând => treapta următoare;
  recapitulare 1/6). ui/GymActivity.kt: desen în perspectivă (omuleți, porți de sticlă, ferăstraie), 1×/10×/MAX, −/+,
  istoric; oprește jocul real cât e deschisă; salvează aceeași memorie marix_runner. adb: am start .ui.GymActivity --es speed max --ei tier 3.
- Plan pe tot drumul (DP pe 13 culoare × rânduri): numărul prezis se propagă (porți în ordine), dușmanii cu număr prin op „•”
  (cartea: SEMN • = scade), granița dintre porți = poarta mai rea, valoare discountată cu distanța.
- Repare găsite cu sala: porțile „+” acuzate de morți (surelyIncreases), o trecere greșită răstoarnă un semn (SSE limitat
  per exemplu + avantaj mare al cărții la început), treci prin poarta din dreptul tău.
- Percepție: tip += „+N” = a doua culoare din interior (ferăstrău albastru cu miez roșu ≠ poartă); numere de scor ignorate;
  numărul dușmanului = maximul văzut (în luptă bula scade); RUN12 reînvață „•”.
- Teste CI: sala 250 niveluri în ~6 s; pe niveluri noi treapta 4: 70% → 80–90% victorii după sală; repetarea ajută (2,71 → 3,21).
- Telefon: 857 niveluri în 2 min (65% → 82% victorii pe sferturi). Joc real 1.5.7: nivel ~306, încă moare în dușmani
  roșii mari (vin spre el; trebuie să crească înainte) și percepția e zgomotoasă (multe „lucruri” false cu tipuri amestecate).
- URMEAZĂ: baza de date cu nivelurile REALE (ce vede MARIX, cu zgomot) rejucate în sală; percepție: urmărirea obiectelor
  între cadre + regiunea drumului; dușmanii care se apropie (viteză laterală spre mine).

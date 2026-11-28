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

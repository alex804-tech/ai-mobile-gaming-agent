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

## ⏳ În lucru / de verificat
- [x] Prima compilare pe GitHub Actions: reușită (build-1, APK ~0,9 MB). Repo: github.com/alex804-tech/ai-mobile-gaming-agent
- [ ] Utilizatorul instalează APK-ul și confirmă: accesibilitate ✓, captură ✓, atingerile merg în joc.
- [ ] Ce 2-3 jocuri vrea utilizatorul să joace AI-ul.

## 🔜 Următorii pași
1. Profile per joc în aplicație (culori pentru Color Target, obiectiv, sfaturi), editabile din interfață.
2. Recunoașterea butoanelor după poză (template matching) + citirea scorului (OCR cu ML Kit).
3. Strategie hibridă: Claude face planul, viziunea rapidă execută (pentru jocuri de reflex).
4. Învățare din demonstrații: înregistrăm cum joci tu → AI-ul te imită.
5. Model mic pe telefon (TensorFlow Lite) pentru jocurile alese.

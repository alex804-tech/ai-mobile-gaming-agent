# 🎮 AI Mobile Gaming Agent — v0.1

Un AI care controlează un telefon Android și joacă jocuri singur:
vede ecranul, recunoaște jocul, decide, atinge/face swipe, învață și ține statistici.

---

## 1. Arhitectura

```
 ┌──────────────── PC (Windows / Mac / Linux) ─────────────────┐
 │                                                             │
 │  Interfață web (browser)  ◄──WebSocket──►  Server (FastAPI) │
 │  START / STOP / AUTO PLAY / LIVE SCREEN / AI THINKING ...    │
 │                                   │                          │
 │                        AgentController (bucla AI)            │
 │   ┌───────────┬──────────────┬───────────┬──────────────┐    │
 │   │ VIZIUNE   │ CREIER       │ MEMORIE   │ JOCURI       │    │
 │   │ OpenCV    │ Meniu →      │ SQLite +  │ profile .yaml│    │
 │   │ amprente, │ Watchdog →   │ caiet per │ + poze de    │    │
 │   │ culori,   │ Strategie    │ joc (JSON)│ butoane      │    │
 │   │ butoane   │ (Explorer /  │           │              │    │
 │   │           │ ColorTarget /│           │              │    │
 │   │           │ VLM-Claude)  │           │              │    │
 │   └───────────┴──────────────┴───────────┴──────────────┘    │
 │                     Strat DISPOZITIV (Device)                │
 │          AdbDevice (telefon real)  |  FakeDevice (demo)      │
 └──────────────────────────┬──────────────────────────────────┘
                            │ USB sau Wi-Fi  (ADB)
                  ┌─────────▼─────────┐
                  │  Telefon Android  │  screencap · input tap/swipe · monkey
                  └───────────────────┘
```

**Bucla AI** (repetată de câteva ori pe secundă):
1. **Observă**: ia ultima captură de ecran + aplicația deschisă.
2. **Decide**, în ordinea:
   - *Watchdog*: dacă am ieșit din joc (reclamă, magazin), apasă BACK sau redeschide jocul (în AUTO PLAY).
   - *Navigator de meniu*: dacă recunoaște un buton cunoscut (PLAY, RETRY, NEXT), îl apasă.
   - *Anti-blocare*: dacă ecranul nu se mai schimbă, încearcă altceva.
   - *Strategia* jocului.
3. **Acționează**: atingere, swipe, apăsare lungă sau tastă.
4. **Învață**: compară ecranul de dinainte și de după, calculează recompensa și o dă strategiei.

**Strategii incluse**

| Strategie | Când e bună | Cum învață |
|---|---|---|
| `explorer` | orice joc, offline, meniuri, jocuri simple/idle | algoritm UCB: ține minte ce acțiuni produc progres pe fiecare ecran |
| `color_target` | jocuri de reflex de tip „atinge ținta” | precizie; culorile se setează în profil |
| `vlm` (Claude) | aproape orice joc lent: puzzle, strategie, cărți, RPG, meniuri complicate | își scrie „lecții” despre joc și le folosește în sesiunile următoare |

`auto` = `vlm` dacă ai cheie API, altfel `explorer`.

---

## 2. Ce trebuie instalat (o singură dată)

### Pe PC
1. **Python 3.10+**: https://www.python.org/downloads/
   La instalarea pe Windows, bifează **„Add Python to PATH”**.
2. **Android SDK Platform-Tools** (conține `adb`): https://developer.android.com/tools/releases/platform-tools
   Dezarhivează și pune folderul **`platform-tools`** direct în folderul proiectului (lângă `main.py`).
3. *(Opțional)* **cheie API Anthropic**, pentru strategia VLM: https://console.anthropic.com
   Pe Windows (PowerShell): `setx ANTHROPIC_API_KEY "cheia-ta"`, apoi redeschide terminalul.

### Pe telefon
1. *Setări → Despre telefon →* apasă de **7 ori** pe **„Număr versiune”** (Build number).
2. *Setări → Sistem → Opțiuni pentru dezvoltatori →* activează **„Depanare USB”**.
   - **Xiaomi / Redmi / POCO**: activează și **„Depanare USB (Setări de securitate)”**. Fără ea, atingerile sunt blocate.
3. Conectează telefonul cu un cablu **de date** și acceptă mesajul **„Permiteți depanarea USB?”**.

---

## 3. Pornire

**Windows**: dublu-clic pe `start_windows.bat` (prima dată instalează automat bibliotecile).
**Mac/Linux**: `./start_mac_linux.sh`

Manual:
```bash
python -m venv .venv
.venv\Scripts\activate          # Windows   (Mac/Linux: source .venv/bin/activate)
pip install -r requirements.txt
python check_setup.py           # verifică Python, adb, telefon, captură, atingeri
python main.py                  # deschide interfața: http://127.0.0.1:8765
```

În interfață:
1. Alege telefonul (sau **Telefon simulat (Demo)**) → **Conectează**.
2. Clic pe LIVE SCREEN = atingere manuală (test că se controlează telefonul).
3. **AUTO PLAY**: AI-ul deschide jocul, joacă, repetă nivelurile și revine după reclame.
   **START AI**: joacă ce e pe ecran acum.

---

## 4. Adăugarea unui joc nou

1. Deschide jocul pe telefon. În panoul **GAME DETECTION** vezi numele pachetului (ex: `com.kiloo.subwaysurf`).
2. Copiază `agent/games/profiles/_template.yaml` → `numejoc.yaml`, completează `packages`, `strategy`, `objective`, `hints`.
3. *(Opțional)* decupează din capturi butoanele (PLAY, RETRY…) și salvează-le ca PNG în `agent/games/profiles/templates/numejoc/`.
4. Repornește aplicația.

Strategie nouă: un fișier în `agent/brain/strategies/` cu o clasă `@register_strategy` + o linie în `strategies/__init__.py`.

---

## 5. Teste
```bash
python -m pytest -q
```
17 teste: comenzile ADB (simulate), viziunea, strategiile, bucla AI pe telefonul simulat (pornire joc, puncte, revenire după reclamă), API-ul și interfața.

---

## 6. Limite oneste (v0.1)
- **Folosește-l pe jocuri single-player/offline.** În jocurile online competitive, boții încalcă de obicei regulile și pot duce la ban.
- AI-ul nu face cumpărături: VLM are interdicție explicită, dar **nu lăsa metode de plată salvate fără parolă** pe telefon.
- Captura prin ADB durează ~0,2–1 s. Pentru jocuri foarte rapide urmează streaming video (scrcpy).
- Unele aplicații blochează capturile (ecran negru, FLAG_SECURE).
- Scorul real se citește deocamdată doar în demo. Pe telefon, citirea scorului cu OCR vine în etapa următoare.

## 7. Structura
```
main.py, check_setup.py, config.yaml
agent/device/     adb_device.py (telefon real), fake_device.py (simulator + joc demo)
agent/vision/     screen.py (OpenCV), templates.py (recunoaștere butoane)
agent/brain/      actions.py, strategy_base.py, menu.py, strategies/{explorer,color_target,vlm}.py
agent/games/      registry.py, profiles/*.yaml (+ templates/)
agent/memory/     store.py (SQLite + memoria fiecărui joc)
agent/core/       agent_loop.py (bucla AI), hub.py (starea pentru interfață)
agent/web/        server.py (FastAPI), static/index.html (interfața)
tests/            teste automate
data/             (creat automat) baza de date și memoria AI-ului
```

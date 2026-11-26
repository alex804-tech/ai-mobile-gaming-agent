# 🎮 AI Mobile Gaming Agent

Un AI care joacă singur jocuri pe telefonul Android, **direct pe telefon** (fără PC, fără ADB).

| Folder | Ce conține |
|---|---|
| `android/` | **Aplicația Android** (principală): AI-ul rulează pe telefon |
| `pc/` | Versiunea Python pentru PC, prin ADB (opțională, ca laborator de teste) |

---

## 📲 Instalare pe telefon

1. **Descarcă APK-ul:** pe telefon, deschide pagina proiectului pe GitHub → **Releases** → cea mai nouă versiune → **AI-Gaming-Agent.apk**.
   Link direct, mereu spre ultima versiune: `https://github.com/<utilizator>/ai-mobile-gaming-agent/releases/latest/download/AI-Gaming-Agent.apk`
2. **Instalează-l:** deschide fișierul descărcat. Dacă telefonul întreabă, permite „Instalare din surse necunoscute” pentru browser.
   Dacă apare *Play Protect*, alege „Instalează oricum”. Aplicația e a ta și nu e în Magazin Play.
3. **Deschide „AI Gaming Agent”** și urmează cei 3 pași din cardul *PREGĂTIRE*:
   1. **Serviciul de accesibilitate** → *Activează* → găsește „AI Gaming Agent” → pornește-l.
      - Pe Android 13+ poate apărea „Setare restricționată”. Atunci mergi la *Setări → Aplicații → AI Gaming Agent → ⋮ (sus-dreapta) → Permite setări restricționate* și încearcă din nou.
   2. **Captura ecranului** → *Pornește* → alege **Întregul ecran** → *Începe*.
   3. *(Opțional)* **Cheie API Claude**, pentru strategia VLM (AI-ul care „înțelege” orice joc): https://console.anthropic.com
4. **Joacă:**
   - **Din aplicație:** alege jocul și strategia → **START AI** (sau **AUTO PLAY**).
   - **Din joc:** apasă pe bulina plutitoare **🎮 AI** → **START**.

> Captura ecranului trebuie repornită după fiecare restart al telefonului. Android cere asta pentru siguranță.

## 🧠 Cum funcționează

```
 Ecran ──(captură MediaProjection)──► VIZIUNE ──► CREIER ──► MÂINI ──(gesturi Accessibility)──► Joc
                                                    │
                                                 MEMORIE (lecții + statistici, salvate pe telefon)
```

Bucla AI: **observă → decide → acționează → învață**. Ordinea deciziei:
1. **Pauză**, dacă e deschisă aplicația AI.
2. **Watchdog**, dacă a ieșit din joc (reclamă, magazin): BACK sau redeschide jocul (în AUTO PLAY).
3. **Anti-blocare**, dacă ecranul nu se mai schimbă.
4. **Strategia**:

| Strategie | Pentru | Învățare |
|---|---|---|
| Explorer | orice joc, offline | UCB: ține minte ce acțiuni produc progres pe fiecare ecran |
| Color Target | jocuri de reflex („atinge ținta verde, evită roșul”) | precizie |
| VLM (Claude) | aproape orice joc lent: puzzle, strategie, cărți, RPG, meniuri | își scrie „lecții” despre joc, folosite în sesiunile următoare |

## 🔧 Cum se compilează
Automat, prin GitHub Actions (`.github/workflows/build-apk.yml`), la fiecare modificare în `android/`.
APK-ul apare în **Releases**. Manual: deschide `android/` în Android Studio → *Build APK*.

## Structura codului (`android/app/src/main/java/ro/aigaming/agent/`)
```
MainActivity.kt                    interfața: START/STOP/AUTO PLAY, LIVE SCREEN, GAME DETECTION,
                                   AI THINKING, STATISTICS, GAME STRATEGY
capture/ScreenCaptureService.kt    OCHII: captura ecranului
control/GameAccessibilityService.kt MÂINILE: tap / swipe / apăsare lungă / BACK / deschidere joc
ui/OverlayController.kt            panoul plutitor 🎮 AI peste joc
vision/                            analiza imaginii (culori, butoane, schimbări, amprente)
brain/                             strategiile (Explorer, ColorTarget, VLM) + acțiuni
core/AgentEngine.kt                bucla AI
memory/GameMemory.kt               memoria fiecărui joc
```

## ⚠️ Limite
- Folosește-l pe jocuri **single-player**. Jocurile online cu anti-cheat pot detecta serviciile de accesibilitate și pot da ban.
- AI-ul are interdicție să cumpere, dar **protejează-ți plățile din Magazin Play cu parolă/amprentă**.
- Unele aplicații blochează captura (ecran negru).
- Strategia VLM trimite capturi de ecran la Claude (internet + cheie API, cu cost per utilizare).

# Radar Stampanti

App con interfaccia grafica per trovare e usare le stampanti sul Wi-Fi di casa.

## Avvio
1. Serve **Python 3** (Windows: scaricalo da python.org e spunta "Add to PATH").
2. Doppio clic su **avvia.bat** (Windows) o **avvia.command** (Mac). Su Linux: `python3 radar.py`.
3. Si apre il browser su `http://127.0.0.1:8631`. Tocca il radar.

## Cosa fa
- Cerca le stampanti con Bonjour/mDNS e scansionando la rete (porte 631 IPP e 9100 RAW)
- Mostra icona, stato (pronta / in stampa / ferma), avvisi (carta finita, sportello aperto…) e livelli inchiostro
- Stampa file trascinati (PDF, JPG, PNG, TXT) con numero di copie
- Pagina di prova, link al pannello web della stampante, aggiunta manuale per IP

Aprendo `index.html` da solo parte in **modalità demo** con stampanti finte.

## Se non trova niente
- Il computer e la stampante devono stare sulla **stessa rete** (stesso Wi-Fi, non la rete "ospiti").
- Se la stampante è su un ripetitore con rete diversa, stampa dalla stampante il "rapporto di rete" per vedere il suo IP e usa **Aggiungi per IP**.
- Le reti `DIRECT-xx-…` sono il Wi-Fi Direct della stampante: collegati a quella per usarla senza router.

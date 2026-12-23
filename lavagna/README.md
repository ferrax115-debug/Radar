# Lavagna

App Android (8.1 o più recente) per disegnare dal blocco schermo, senza sbloccare.

- **Notifica fissa sul blocco**: mostra il disegno; un tocco apre la lavagna sopra il blocco.
- **Sfondo del blocco** (opzionale, menu ⋮): il disegno diventa lo sfondo e si aggiorna da solo.
- **Widget**: per la Home, e per il blocco schermo sui telefoni che accettano widget lì.

Niente internet: il disegno resta sul telefono. Chiunque abbia in mano il telefono può vederlo e modificarlo.

`Lavagna.apk` è pronto da installare. Per ricompilarlo: `ANDROID_JAR=... ./build.sh` (requisiti nello script).
La chiave di firma (`lavagna.jks`) non è nel repo: un APK firmato con un'altra chiave si installa solo dopo aver
disinstallato quello vecchio.

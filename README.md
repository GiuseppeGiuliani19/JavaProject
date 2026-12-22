# Bank_sys

Gestionale bancario desktop in Java Swing: clienti, conti, depositi, prelievi e bonifici, con database MySQL.

## Avvio

1. Crea il database con gli script di [DB_SQL_for_JAVA](https://github.com/GiuseppeGiuliani19/DB_SQL_for_JAVA).
2. Scarica `mysql-connector-j-8.3.0.jar` e mettilo nella cartella principale del progetto, accanto a `Bank_sys`.
3. Imposta le variabili d'ambiente:

| Variabile | Predefinito |
|---|---|
| `DB_URL` | `jdbc:mysql://localhost/hsbank` |
| `DB_USER` | `root` |
| `DB_PASSWORD` | vuota |

4. Apri `Bank_sys` in NetBeans (JDK 20 o successivo) ed esegui `mainmenu`.

Le operazioni sul database sono tutte in `Bank.java`; le altre classi sono finestre.

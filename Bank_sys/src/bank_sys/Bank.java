package bank_sys;

import java.awt.Component;
import java.sql.Connection;
import java.sql.DataTruncation;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.swing.JOptionPane;

/**
 * Operazioni sul database della banca, usate da tutte le finestre.
 *
 * La connessione si configura con le variabili d'ambiente DB_URL, DB_USER e DB_PASSWORD.
 */
public final class Bank {

    /** Errore da mostrare all'utente, per esempio saldo insufficiente. */
    public static class BankException extends Exception {
        public BankException(String message) {
            super(message);
        }
    }

    public record AccountInfo(String customerId, String firstName, String lastName, int balance) {
    }

    private Bank() {
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    public static Connection connect() throws SQLException {
        return DriverManager.getConnection(
                env("DB_URL", "jdbc:mysql://localhost/hsbank"), env("DB_USER", "root"), env("DB_PASSWORD", ""));
    }

    /** Mostra un messaggio comprensibile e registra i dettagli tecnici nel log. */
    public static void showError(Component parent, Exception ex) {
        String message = ex.getMessage();
        if (!(ex instanceof BankException)) {
            Logger.getLogger(Bank.class.getName()).log(Level.SEVERE, null, ex);
            message = "Operazione non riuscita: problema con il database.";
        }
        JOptionPane.showMessageDialog(parent, message, "Errore", JOptionPane.ERROR_MESSAGE);
    }

    public static int parseAmount(String text) throws BankException {
        try {
            int amount = Integer.parseInt(text.trim());
            if (amount > 0) {
                return amount;
            }
        } catch (NumberFormatException ex) {
            // gestito sotto: stesso messaggio per testo e numeri non validi
        }
        throw new BankException("L'importo deve essere un numero intero maggiore di zero.");
    }

    private static String required(String text, String field) throws BankException {
        if (text == null || text.isBlank()) {
            throw new BankException("Compila il campo: " + field);
        }
        return text.trim();
    }

    public static String nextCustomerId() throws SQLException {
        return nextId("select max(cast(substring(cust_id, 3) as unsigned)) from customer", "CS");
    }

    public static String nextAccountId() throws SQLException {
        return nextId("select max(cast(substring(acc_id, 2) as unsigned)) from account", "A");
    }

    private static String nextId(String query, String prefix) throws SQLException {
        try (Connection con = connect(); PreparedStatement st = con.prepareStatement(query);
                ResultSet rs = st.executeQuery()) {
            rs.next();
            return prefix + String.format("%03d", rs.getLong(1) + 1); // 0 se la tabella è vuota
        }
    }

    public static void addCustomer(String id, String firstName, String lastName, String street, String city,
            String phone) throws SQLException, BankException {
        required(firstName, "nome");
        required(lastName, "cognome");
        if (!required(phone, "telefono").matches("\\+?[0-9 ]{5,20}")) {
            throw new BankException("Il telefono può contenere solo cifre, spazi e un + iniziale.");
        }
        try (Connection con = connect()) {
            update(con, "insert into customer(cust_id, firstname, lastname, street, city, phone) values(?,?,?,?,?,?)",
                    id, firstName.trim(), lastName.trim(), street.trim(), city.trim(), phone.trim());
        }
    }

    public static String findCustomerName(String customerId) throws SQLException, BankException {
        try (Connection con = connect();
                PreparedStatement st = con.prepareStatement("select firstname, lastname from customer where cust_id = ?")) {
            st.setString(1, customerId.trim());
            try (ResultSet rs = st.executeQuery()) {
                if (!rs.next()) {
                    throw new BankException("Cliente non trovato");
                }
                return rs.getString(1) + " " + rs.getString(2);
            }
        }
    }

    public static void createAccount(String accountId, String customerId, String type, String balance)
            throws SQLException, BankException {
        findCustomerName(customerId);
        if (type == null) {
            throw new BankException("Scegli il tipo di conto.");
        }
        int amount = "0".equals(balance.trim()) ? 0 : parseAmount(balance);
        try (Connection con = connect()) {
            update(con, "insert into account(acc_id, cust_id, acc_type, balance) values(?,?,?,?)",
                    accountId, customerId.trim(), type, amount);
        }
    }

    public static AccountInfo findAccount(String accountId) throws SQLException, BankException {
        try (Connection con = connect()) {
            return readAccount(con, accountId, "");
        }
    }

    private static AccountInfo readAccount(Connection con, String accountId, String lock)
            throws SQLException, BankException {
        try (PreparedStatement st = con.prepareStatement(
                "select c.cust_id, c.firstname, c.lastname, a.balance from account a "
                + "join customer c on c.cust_id = a.cust_id where a.acc_id = ?" + lock)) {
            st.setString(1, accountId.trim());
            try (ResultSet rs = st.executeQuery()) {
                if (!rs.next()) {
                    throw new BankException("Conto non trovato: " + accountId.trim());
                }
                return new AccountInfo(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4));
            }
        }
    }

    /** Restituisce il nuovo saldo. */
    public static int deposit(String accountId, String date, int amount) throws SQLException, BankException {
        return inTransaction(con -> {
            AccountInfo account = readAccount(con, accountId, " for update");
            update(con, "insert into deposit(acc_id, cust_id, date, balance, deposit) values(?,?,?,?,?)",
                    accountId.trim(), account.customerId(), date, account.balance(), amount);
            changeBalance(con, accountId, amount);
            return account.balance() + amount;
        });
    }

    /** Restituisce il nuovo saldo. */
    public static int withdraw(String accountId, String date, int amount) throws SQLException, BankException {
        return inTransaction(con -> {
            AccountInfo account = readAccount(con, accountId, " for update");
            requireFunds(account, amount);
            update(con, "insert into withdraw(acc_id, cust_id, date, balance, withdraw) values(?,?,?,?,?)",
                    accountId.trim(), account.customerId(), date, account.balance(), amount);
            changeBalance(con, accountId, -amount);
            return account.balance() - amount;
        });
    }

    /** Restituisce il nuovo saldo del mittente. */
    public static int transfer(String from, String to, int amount) throws SQLException, BankException {
        String sender = required(from, "conto mittente");
        String receiver = required(to, "conto destinatario");
        if (sender.equalsIgnoreCase(receiver)) {
            throw new BankException("I due conti devono essere diversi.");
        }
        return inTransaction(con -> {
            // Blocca i conti sempre nello stesso ordine, così due bonifici incrociati non si aspettano a vicenda
            boolean senderFirst = sender.compareToIgnoreCase(receiver) < 0;
            AccountInfo first = readAccount(con, senderFirst ? sender : receiver, " for update");
            AccountInfo second = readAccount(con, senderFirst ? receiver : sender, " for update");
            AccountInfo account = senderFirst ? first : second;
            requireFunds(account, amount);
            changeBalance(con, sender, -amount);
            changeBalance(con, receiver, amount);
            update(con, "insert into transfer(f_account, to_account, amount) values(?,?,?)", sender, receiver, amount);
            return account.balance() - amount;
        });
    }

    private static void requireFunds(AccountInfo account, int amount) throws BankException {
        if (account.balance() < amount) {
            throw new BankException("Saldo insufficiente: disponibili " + account.balance());
        }
    }

    private static void changeBalance(Connection con, String accountId, int delta) throws SQLException, BankException {
        update(con, "update account set balance = balance + ? where acc_id = ?", delta, accountId.trim());
    }

    private static void update(Connection con, String sql, Object... values) throws SQLException, BankException {
        try (PreparedStatement st = con.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                st.setObject(i + 1, values[i]);
            }
            st.executeUpdate();
        } catch (DataTruncation e) {
            throw new BankException("Valore troppo lungo, oppure saldo oltre il massimo consentito.");
        }
    }

    private interface Operation {
        int run(Connection con) throws SQLException, BankException;
    }

    /** O vanno a buon fine tutti i passaggi, o non ne resta nessuno. */
    private static int inTransaction(Operation operation) throws SQLException, BankException {
        try (Connection con = connect()) {
            con.setAutoCommit(false);
            try {
                int result = operation.run(con);
                con.commit();
                return result;
            } catch (SQLException | BankException | RuntimeException ex) {
                con.rollback();
                throw ex;
            }
        }
    }
}

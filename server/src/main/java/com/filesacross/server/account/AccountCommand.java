package com.filesacross.server.account;

import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.History;
import com.filesacross.core.signin.EmailAddress;
import com.filesacross.core.signin.SuperAdminAccount;
import com.filesacross.core.signin.SuperAdminAccount.NewLink;
import com.filesacross.core.signin.SuperAdminAccount.State;
import com.filesacross.server.config.ClockProducer;
import com.filesacross.server.config.Settings;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * The private command that creates the Super Admin, or resets that sign-in. It uses the database
 * role that owns the tables, whose password the running server never has. The link goes only to the
 * terminal, and the email address is asked for there, so neither is in a list of processes or a
 * log.
 */
public final class AccountCommand {

  public static final String NAME = "account";
  public static final String RESET = "--reset";

  private final SuperAdminAccount account;
  private final String staffOrigin;
  private final BufferedReader in;
  private final PrintStream out;

  AccountCommand(
      SuperAdminAccount account, String staffOrigin, BufferedReader in, PrintStream out) {
    this.account = account;
    this.staffOrigin = staffOrigin;
    this.in = in;
    this.out = out;
  }

  public static AccountCommand of(Settings settings, BufferedReader in, PrintStream out) {
    var database = new PGSimpleDataSource();
    database.setUrl(settings.get(Settings.DB_URL));
    database.setUser(settings.get(Settings.MIGRATION_DB_USER));
    database.setPassword(settings.get(Settings.MIGRATION_DB_PASSWORD));
    var clock = ClockProducer.shared();
    return new AccountCommand(
        new SuperAdminAccount(new Transactions(database), new Gate(), new History(clock), clock),
        settings.get(Settings.STAFF_ORIGIN),
        in,
        out);
  }

  /** True when there is a new link. Otherwise nothing changed, and the reason was shown. */
  public boolean run(boolean reset) throws IOException {
    var state = account.state();
    if (reset) {
      if (state == State.NONE) {
        out.println("There is no Super Admin yet. Run the command without " + RESET);
        return false;
      }
      show(account.reset(new Caller.ServerCommand()));
      return true;
    }
    if (state == State.FINISHED) {
      out.println(
          "The Super Admin is already set up, and nothing was changed. To stop everything that signs"
              + " in now, the passkeys too, and set it up again, add "
              + RESET);
      return false;
    }
    if (state == State.WAITING) {
      out.println("The last set-up was never finished. The new link replaces the earlier one.");
    }
    out.print("Email address of the Super Admin: ");
    out.flush();
    var email = EmailAddress.of(in.readLine());
    if (email.isEmpty()) {
      out.println("This is not an email address. Nothing was changed");
      return false;
    }
    show(account.create(new Caller.ServerCommand(), email.get()));
    return true;
  }

  /** What is behind "#" is never sent to a server, so it can't get into a web log. */
  private void show(NewLink link) {
    out.printf(
        "%nOpen this link in a browser. It works once, for %d minutes. Give it to nobody:%n%n"
            + "  %s/set-up#%s%n%n",
        link.length().toMinutes(), staffOrigin, link.token());
    if (link.forPasskeys()) {
      out.println(
          "It sets up two new passkeys, so have two devices ready. Both must be finished in that"
              + " time, in the same browser.");
    }
  }
}

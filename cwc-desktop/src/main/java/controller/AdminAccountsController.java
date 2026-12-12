package controller;

import atlantafx.base.theme.Styles;
import fxapp.Main;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.TableCell;
import fxapp.Theme;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.collections.FXCollections;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import model.Account;
import model.AccountSummary;
import model.AccountType;
import model.Validation;
import model.client.AdminClient;
import model.service.PermissionDeniedException;

import java.net.URL;
import java.util.Comparator;
import java.util.Optional;
import java.util.ResourceBundle;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The administrator's account list: ban, unban, delete and (on a server) sign out
 * everywhere. Administrators cannot act on their own account (the buttons are disabled for
 * their own row, and the service or server refuses it anyway). Deleting asks for
 * confirmation first. On a server the list comes in pages ("Load more"), and every request
 * runs off the UI thread ({@link Main#load}).
 */
public class AdminAccountsController implements Initializable, Page {
    private static final Logger LOGGER = Logger.getLogger(AdminAccountsController.class.getName());

    @FXML
    private TableView<AccountSummary> accountTable;
    @FXML
    private TableColumn<AccountSummary, String> idColumn;
    @FXML
    private TableColumn<AccountSummary, AccountType> typeColumn;
    @FXML
    private TableColumn<AccountSummary, String> firstNameColumn;
    @FXML
    private TableColumn<AccountSummary, String> lastNameColumn;
    @FXML
    private TableColumn<AccountSummary, String> emailColumn;
    @FXML
    private TableColumn<AccountSummary, String> statusColumn;
    @FXML
    private Button banButton;
    @FXML
    private Button unbanButton;
    @FXML
    private Button signOutButton;
    @FXML
    private Button deleteButton;
    @FXML
    private Button loadMoreButton;
    @FXML
    private Label message;

    private Main application;
    /** True while a request runs: the actions wait for it. */
    private final SimpleBooleanProperty busy = new SimpleBooleanProperty();
    /** Passed for the next page; null when every account is shown. */
    private String nextAfter;

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        Tables.column(idColumn, AccountSummary::id, Tables::revealInvisible);
        idColumn.setComparator(String.CASE_INSENSITIVE_ORDER);
        Tables.badgeColumn(typeColumn, AccountSummary::type, Enum::name, Badges::roleStyle);
        typeColumn.setComparator(Comparator.comparing(Enum::name));
        Tables.column(firstNameColumn, AccountSummary::firstName, Tables::revealInvisible);
        Tables.column(lastNameColumn, AccountSummary::lastName, Tables::revealInvisible);
        Tables.column(emailColumn, AccountSummary::email, Tables::revealInvisible);
        statusColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().status()));
        statusColumn.setCellFactory(column -> new TableCell<>() {
            private final Label badge = Badges.badge("", Badges.NEUTRAL);

            {
                setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            }

            @Override
            protected void updateItem(String status, boolean empty) {
                super.updateItem(status, empty);
                AccountSummary row = empty || getTableRow() == null ? null : getTableRow().getItem();
                if (row == null) {
                    setText(null);
                    setGraphic(null);
                    return;
                }
                badge.setText(status);
                badge.getStyleClass().setAll("label", Badges.BADGE, Badges.statusStyle(row.banned()));
                setText(status);
                setGraphic(badge);
            }
        });
        Tables.style(accountTable);
        accountTable.setItems(FXCollections.observableArrayList());
        showLoadMore(false);
    }

    @Override
    public void setApp(Main application) {
        this.application = application;
        var selected = accountTable.getSelectionModel().selectedItemProperty();
        banButton.disableProperty().bind(Bindings.createBooleanBinding(
                () -> busy.get() || selected.get() == null || isSelf(selected.get()) || selected.get().banned(),
                selected, busy));
        unbanButton.disableProperty().bind(Bindings.createBooleanBinding(
                () -> busy.get() || selected.get() == null || isSelf(selected.get()) || !selected.get().banned(),
                selected, busy));
        deleteButton.disableProperty().bind(Bindings.createBooleanBinding(
                () -> busy.get() || selected.get() == null || isSelf(selected.get()), selected, busy));
        signOutButton.disableProperty().bind(deleteButton.disableProperty());
        loadMoreButton.disableProperty().bind(busy);
        boolean signOut = admin().canSignOutEverywhere();
        signOutButton.setVisible(signOut);
        signOutButton.setManaged(signOut);
        javafx.scene.Node emptyPlaceholder = accountTable.getPlaceholder();
        if (application.getBackend().isRemote()) {
            accountTable.setPlaceholder(new Label("Loading…"));
        }
        loadPage(null, () -> accountTable.setPlaceholder(emptyPlaceholder));
    }

    private boolean isSelf(AccountSummary summary) {
        Account me = application.getLoggedAccount();
        return me != null && me.getIdKey().equals(Validation.idKey(summary.id()));
    }

    private AdminClient admin() {
        return application.getBackend().admin();
    }

    /**
     * Loads a page of accounts: the first one replaces the table, later ones are added.
     */
    private void loadPage(String after, Runnable done) {
        Account viewer = application.getLoggedAccount();
        busy.set(true);
        application.load(() -> admin().accounts(viewer, after), page -> {
            busy.set(false);
            done.run();
            if (after == null) {
                accountTable.getItems().setAll(page.items());
            } else {
                accountTable.getItems().addAll(page.items());
            }
            nextAfter = page.nextAfter();
            showLoadMore(nextAfter != null);
        }, error -> {
            busy.set(false);
            done.run();
            failed("Could not load accounts", error);
        });
    }

    /**
     * Loads the next page of accounts.
     */
    @FXML
    private void loadMorePressed() {
        if (nextAfter != null) {
            loadPage(nextAfter, () -> { });
        }
    }

    private void showLoadMore(boolean more) {
        loadMoreButton.setVisible(more);
        loadMoreButton.setManaged(more);
    }

    /**
     * Bans the selected account.
     */
    @FXML
    private void banPressed() {
        setBanned(true);
    }

    /**
     * Lifts the ban on the selected account.
     */
    @FXML
    private void unbanPressed() {
        setBanned(false);
    }

    private void setBanned(boolean banned) {
        AccountSummary selected = accountTable.getSelectionModel().getSelectedItem();
        if (selected == null) {
            return;
        }
        Account actor = application.getLoggedAccount();
        busy.set(true);
        application.load(() -> admin().setBanned(actor, selected.id(), banned), updated -> {
            busy.set(false);
            replace(selected, updated);
            showMessage((banned ? "Banned " : "Unbanned ") + Tables.revealInvisible(selected.id()), Banners.Kind.SUCCESS);
        }, error -> {
            busy.set(false);
            failed("Could not change the account", error);
        });
    }

    /**
     * Ends all sessions of the selected account (on a server).
     */
    @FXML
    private void signOutPressed() {
        AccountSummary selected = accountTable.getSelectionModel().getSelectedItem();
        if (selected == null) {
            return;
        }
        Account actor = application.getLoggedAccount();
        busy.set(true);
        application.load(() -> admin().signOutEverywhere(actor, selected.id()), count -> {
            busy.set(false);
            showMessage("Signed " + Tables.revealInvisible(selected.id()) + " out everywhere (" + count
                    + (count == 1 ? " session)" : " sessions)"), Banners.Kind.SUCCESS);
        }, error -> {
            busy.set(false);
            failed("Could not sign the account out", error);
        });
    }

    /**
     * Deletes the selected account after asking for confirmation.
     */
    @FXML
    private void deletePressed() {
        AccountSummary selected = accountTable.getSelectionModel().getSelectedItem();
        if (selected == null) {
            return;
        }
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                "Delete the account " + Tables.revealInvisible(selected.id()) + "? Its reports are kept.",
                ButtonType.OK, ButtonType.CANCEL);
        confirm.setTitle("Delete account");
        confirm.setHeaderText("Delete account");
        confirm.initOwner(accountTable.getScene().getWindow());
        Theme.style(confirm);
        Button ok = (Button) confirm.getDialogPane().lookupButton(ButtonType.OK);
        ok.setText("Delete");
        ok.getStyleClass().add(Styles.DANGER);
        // Nothing is the default: ENTER must not delete. ESC cancels.
        ok.setDefaultButton(false);
        Optional<ButtonType> answer = confirm.showAndWait();
        if (answer.isEmpty() || answer.get() != ButtonType.OK) {
            return;
        }
        Account actor = application.getLoggedAccount();
        busy.set(true);
        application.load(() -> {
            admin().delete(actor, selected.id());
            return Boolean.TRUE;
        }, deleted -> {
            busy.set(false);
            accountTable.getItems().remove(selected);
            showMessage("Deleted " + Tables.revealInvisible(selected.id()), Banners.Kind.SUCCESS);
        }, error -> {
            busy.set(false);
            failed("Could not delete the account", error);
        });
    }

    /** Puts the account as it is now in place of its row, still selected. */
    private void replace(AccountSummary old, AccountSummary now) {
        int index = accountTable.getItems().indexOf(old);
        if (index < 0) {
            return;
        }
        accountTable.getItems().set(index, now);
        accountTable.getSelectionModel().select(index);
    }

    private void failed(String what, Throwable error) {
        if (error instanceof IllegalArgumentException || error instanceof PermissionDeniedException) {
            showMessage(error.getMessage(), Banners.Kind.DANGER);
        } else {
            LOGGER.log(Level.SEVERE, what, error);
            showMessage(what + ": " + error.getMessage(), Banners.Kind.DANGER);
        }
    }

    private void showMessage(String text, Banners.Kind kind) {
        Banners.show(message, text, kind);
    }
}

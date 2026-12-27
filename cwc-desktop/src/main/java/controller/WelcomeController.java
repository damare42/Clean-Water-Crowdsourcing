package controller;

import fxapp.Main;
import fxapp.Theme;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputDialog;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import model.client.AuthClient;
import model.client.LocalBackend;
import model.client.SignInResult;
import model.remote.ServerConfig;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The welcome page with the sign-in form. The password is checked on a background thread
 * (hashing takes a moment); the form is disabled meanwhile. A refused sign-in shows why:
 * invalid id or password, banned account (only after a correct password) or too many
 * failed attempts.
 */
public class WelcomeController implements Page {
    private static final Logger LOGGER = Logger.getLogger(WelcomeController.class.getName());
    /** Below this window width the brand panel is hidden. */
    static final double HERO_MIN_WIDTH = 1000;

    @FXML
    private HBox welcomePage;
    @FXML
    private Region hero;
    @FXML
    private HBox compactBrand;
    @FXML
    private TextField accountId;
    @FXML
    private PasswordField password;
    @FXML
    private Label errorMessage;
    @FXML
    private Button signInButton;
    @FXML
    private Button createAccountButton;
    @FXML
    private ComboBox<String> connectionChoice;
    @FXML
    private HBox privacyRow;

    private final ProgressIndicator busyIndicator = new ProgressIndicator();
    private Main application;

    @FXML
    private void initialize() {
        busyIndicator.setPrefSize(16, 16);
        busyIndicator.setMaxSize(16, 16);
        busyIndicator.setMinSize(16, 16);
        responsiveHero(welcomePage, hero, compactBrand);
        Platform.runLater(accountId::requestFocus);
    }

    /**
     * Shows the brand panel only when the page is wide enough; the card then shows a
     * small brand line instead.
     */
    static void responsiveHero(Region page, Node hero, Node compactBrand) {
        page.widthProperty().addListener((observable, old, width) -> {
            boolean wide = width.doubleValue() >= HERO_MIN_WIDTH;
            hero.setVisible(wide);
            hero.setManaged(wide);
            compactBrand.setVisible(!wide);
            compactBrand.setManaged(!wide);
        });
    }

    /**
     * Sets the welcome page up.
     * @param application the main application of welcome page
     */
    @Override
    public void setApp(Main application) {
        this.application = application;
        showConnection();
        connectionChoice.getSelectionModel().selectedIndexProperty().addListener((observable, old, index) -> {
            if (!showingConnection && index.intValue() >= 0) {
                connectionChosen(connectionChoice.getItems().get(index.intValue()));
            }
        });
    }

    /** The last item of the connection choice: asks for a server address. */
    static final String CONNECT_TO_SERVER = "Connect to a server\u2026";
    /** True while the choice shows the current mode, which must not count as a change. */
    private boolean showingConnection;

    /**
     * Shows where accounts and reports are kept: "This computer only", the known server (if
     * any) and an item to connect to another server.
     */
    private void showConnection() {
        showingConnection = true;
        List<String> items = new ArrayList<>();
        items.add(LocalBackend.DESCRIPTION);
        application.knownServer().ifPresent(server -> items.add(serverItem(server)));
        items.add(CONNECT_TO_SERVER);
        connectionChoice.getItems().setAll(items);
        connectionChoice.getSelectionModel().select(application.getBackend().isRemote() ? 1 : 0);
        boolean remote = application.getBackend().privacyPage().isPresent();
        privacyRow.setVisible(remote);
        privacyRow.setManaged(remote);
        showingConnection = false;
    }

    /**
     * Opens the server's privacy notice ({@code <server>/privacy}) in the system browser; the
     * address comes from the configured server.
     */
    @FXML
    private void privacyPressed() {
        application.getBackend().privacyPage().ifPresent(url -> application.openExternalLink(url.toString()));
    }

    static String serverItem(ServerConfig server) {
        return "Server: " + server.url();
    }

    private void connectionChosen(String item) {
        Banners.hide(errorMessage);
        if (item.equals(LocalBackend.DESCRIPTION)) {
            application.useLocalMode();
        } else if (item.equals(CONNECT_TO_SERVER)) {
            askForServer();
        } else {
            application.knownServer().ifPresent(application::useServer);
        }
        showConnection();
    }

    /**
     * Asks for a server address (https://, or http:// on this computer) and switches to it.
     */
    private void askForServer() {
        TextInputDialog dialog = new TextInputDialog(application.knownServer().map(ServerConfig::url)
                .orElse("https://"));
        dialog.setTitle("Connect to a server");
        dialog.setHeaderText("Where are the reports shared?");
        dialog.setContentText("Server address:");
        dialog.initOwner(welcomePage.getScene() == null ? null : welcomePage.getScene().getWindow());
        Theme.style(dialog);
        Optional<String> answer = dialog.showAndWait();
        if (answer.isEmpty()) {
            return;
        }
        try {
            application.useServer(ServerConfig.parse(answer.get()));
        } catch (IllegalArgumentException e) {
            Banners.show(errorMessage, e.getMessage(), Banners.Kind.DANGER);
        }
    }

    /**
     * Shows why the app returned to the sign-in page (e.g. the server ended the session
     * because the account was banned).
     *
     * @param text the message
     */
    public void showNotice(String text) {
        Banners.show(errorMessage, text, Banners.Kind.WARNING);
    }

    /**
     * Checks the username and password and, if they are right, signs the account in.
     */
    @FXML
    private void signInPressed() {
        if (signInButton.isDisabled()) {
            return;
        }
        String id = accountId.getText();
        char[] secret = password.getText().toCharArray();
        AuthClient auth = application.getBackend().auth();
        setBusy(true);
        application.runInBackground(() -> {
            try {
                return auth.signIn(id, secret);
            } finally {
                Arrays.fill(secret, '\0');
            }
        }, this::loginChecked, this::loginFailed);
    }

    private void loginChecked(SignInResult result) {
        setBusy(false);
        if (welcomePage.getScene() == null) {
            // The app left the welcome page while the password was being checked.
            return;
        }
        if (result.getAccount().isPresent()) {
            application.loginSucceeded(result.getAccount().get());
            return;
        }
        showError(result.message());
    }

    private void loginFailed(Throwable error) {
        setBusy(false);
        LOGGER.log(Level.SEVERE, "Login failed because of an error", error);
        showError("Could not log in: " + error.getMessage());
    }

    private void setBusy(boolean busy) {
        signInButton.setDisable(busy);
        signInButton.setGraphic(busy ? busyIndicator : null);
        createAccountButton.setDisable(busy);
        // Where to sign in cannot change while signing in.
        connectionChoice.setDisable(busy);
        accountId.setDisable(busy);
        password.setDisable(busy);
    }

    private void showError(String text) {
        password.clear();
        Banners.show(errorMessage, text, Banners.Kind.DANGER);
        password.requestFocus();
    }

    /**
     * Opens the registration page.
     */
    @FXML
    private void registrationPressed() {
        if (!createAccountButton.isDisabled()) {
            application.gotoRegistration();
        }
    }
}

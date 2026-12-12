package controller;

import fxapp.Main;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.VBox;
import model.Account;
import model.Validation;
import model.geo.LocationMode;
import model.geo.LocationService;
import model.persistence.DataAccessException;
import model.service.PermissionDeniedException;

import java.net.URL;
import java.util.Arrays;
import java.util.ResourceBundle;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Controls the profile page, where the logged-in user edits their details.
 */
public class ProfileController implements Initializable, Page {
    private static final Logger LOGGER = Logger.getLogger(ProfileController.class.getName());

    @FXML
    private TextField accountType;
    @FXML
    private TextField user;
    @FXML
    private TextField fname;
    @FXML
    private TextField lname;
    @FXML
    private TextField email;
    @FXML
    private TextField phone;
    @FXML
    private TextArea address;
    @FXML
    private Label message;
    @FXML
    private Label initials;
    @FXML
    private Label fullName;
    @FXML
    private Label roleBadge;
    @FXML
    private Label handle;

    @FXML
    private ScrollPane profileScroll;
    @FXML
    private VBox privacySection;
    @FXML
    private ToggleGroup locationModeGroup;
    @FXML
    private RadioButton locationModeIp;
    @FXML
    private RadioButton locationModeTimeZone;
    @FXML
    private RadioButton locationModeOff;
    @FXML
    private Label locationIpNote;
    @FXML
    private VBox passwordSection;
    @FXML
    private Label passwordMessage;
    @FXML
    private PasswordField currentPassword;
    @FXML
    private PasswordField newPassword;
    @FXML
    private PasswordField newPasswordConfirm;
    @FXML
    private Button changePasswordButton;

    private final FieldErrors fieldErrors = new FieldErrors();
    /** True while the page selects the stored mode, which must not count as a change. */
    private boolean showingMode;

    private Main application;
    /** True while a save runs (server mode), so a second click does not save twice. */
    private boolean saving;
    @FXML
    private Button saveButton;

    /**
     * Sets up the profile page with the logged-in account's details.
     * @param application the main application
     */
    @Override
    public void setApp(Main application) {
        this.application = application;
        Account loggedAccount = application.getLoggedAccount();
        accountType.setText(loggedAccount.getType().name());
        user.setText(loggedAccount.getId());
        fname.setText(loggedAccount.getFname());
        lname.setText(loggedAccount.getLname());
        email.setText(loggedAccount.getEmail());
        phone.setText(loggedAccount.getPhone());
        address.setText(loggedAccount.getAddress());
        showIdentity(loggedAccount);
        boolean passwords = application.getBackend().profile().canChangePassword();
        passwordSection.setVisible(passwords);
        passwordSection.setManaged(passwords);
        showLocationSetting();
    }

    /**
     * Shows the location setting of this installation. A change is saved at once (it
     * is a setting of the computer, not part of the profile).
     */
    private void showLocationSetting() {
        LocationService locations = application.getContext().getLocationService();
        String host = locations.ipLookupAvailable() ? locations.providerHost() : "";
        locationModeIp.setText(host.isEmpty() ? "Look up using my internet address"
                : "Look up using my internet address \u2013 sends your IP address to " + host);
        boolean ipAvailable = locations.ipLookupAvailable();
        locationModeIp.setDisable(!ipAvailable);
        locationIpNote.setVisible(!ipAvailable);
        locationIpNote.setManaged(!ipAvailable);
        showingMode = true;
        locationModeGroup.selectToggle(switch (locations.effectiveMode()) {
            case IP_LOOKUP -> locationModeIp;
            case TIME_ZONE -> locationModeTimeZone;
            case OFF -> locationModeOff;
        });
        showingMode = false;
        locationModeGroup.selectedToggleProperty().addListener((observable, old, selected) -> {
            if (selected == null) {
                // A radio group always has a choice: keep the old one.
                old.setSelected(true);
            } else if (!showingMode) {
                saveLocationMode(selected == locationModeIp ? LocationMode.IP_LOOKUP
                        : selected == locationModeTimeZone ? LocationMode.TIME_ZONE : LocationMode.OFF);
            }
        });
    }

    private void saveLocationMode(LocationMode mode) {
        try {
            application.getContext().getLocationService().setMode(application.getLoggedAccount(), mode);
            application.locationSettingChanged();
            application.showToast("Location setting saved");
        } catch (DataAccessException e) {
            LOGGER.log(Level.SEVERE, "Could not save the location setting", e);
            showMessage("Could not save the location setting: " + e.getMessage(), Banners.Kind.DANGER);
        }
    }

    /**
     * Scrolls to the Privacy section and puts the keyboard focus on the chosen option.
     */
    public void showPrivacy() {
        profileScroll.setVvalue(1.0);
        if (locationModeGroup.getSelectedToggle() instanceof RadioButton selected) {
            selected.requestFocus();
        }
    }

    private void showIdentity(Account account) {
        initials.setText(ShellController.initialsOf(account));
        String name = (account.getFname() + " " + account.getLname()).trim();
        fullName.setText(name.isEmpty() ? account.getId() : name);
        roleBadge.setText(account.getType().name());
        roleBadge.getStyleClass().setAll("label", "badge", Badges.roleStyle(account.getType()));
        roleBadge.setMinWidth(Label.USE_PREF_SIZE);
        handle.setText("@" + account.getId());
    }

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        fieldErrors.on(Validation.MSG_INVALID_NAME, fname, lname)
                .on(Validation.MSG_INVALID_EMAIL, email);
    }

    /**
     * Saves the profile. If any field is invalid nothing is saved and the error is shown.
     */
    @FXML
    private void savePressed() {
        if (saving) {
            return;
        }
        Account self = application.getLoggedAccount();
        String first = fname.getText();
        String last = lname.getText();
        String mail = email.getText();
        String tel = phone.getText();
        String where = address.getText();
        setSaving(true);
        try {
            application.load(() -> {
                application.getBackend().profile().updateProfile(self, first, last, mail, tel, where);
                return Boolean.TRUE;
            }, this::saved, this::notSaved);
        } catch (RuntimeException e) {
            // An unexpected error on this computer: the page stays usable.
            setSaving(false);
            throw e;
        }
    }

    private void saved(Boolean done) {
        Account self = application.getLoggedAccount();
        setSaving(false);
        fieldErrors.clear();
        showMessage("Profile updated", Banners.Kind.SUCCESS);
        showIdentity(self);
        application.accountChanged();
    }

    private void notSaved(Throwable error) {
        setSaving(false);
        if (error instanceof IllegalArgumentException || error instanceof PermissionDeniedException) {
            showMessage(error.getMessage(), Banners.Kind.DANGER);
            fieldErrors.show(error.getMessage());
        } else {
            LOGGER.log(Level.SEVERE, "Could not save profile", error);
            showMessage("Could not save the profile: " + error.getMessage(), Banners.Kind.DANGER);
        }
    }

    /** While the profile is being saved the Save button cannot be pressed again. */
    private void setSaving(boolean busy) {
        saving = busy;
        saveButton.setDisable(busy);
    }

    /**
     * Changes the password (server mode): checked here first (same rules as registration),
     * then on the server, off the UI thread. The server signs out the other sessions.
     */
    @FXML
    private void changePasswordPressed() {
        if (changePasswordButton.isDisabled()) {
            return;
        }
        char[] current = currentPassword.getText().toCharArray();
        char[] replacement = newPassword.getText().toCharArray();
        char[] confirm = newPasswordConfirm.getText().toCharArray();
        String error = !Validation.isValidPassword(replacement) ? Validation.MSG_INVALID_PASSWORD
                : !Arrays.equals(replacement, confirm) ? Validation.MSG_PASSWORD_MISMATCH
                : current.length == 0 ? "Please enter your current password" : null;
        Arrays.fill(confirm, '\0');
        if (error != null) {
            Arrays.fill(current, '\0');
            Arrays.fill(replacement, '\0');
            Banners.show(passwordMessage, error, Banners.Kind.DANGER);
            return;
        }
        changePasswordButton.setDisable(true);
        application.runInBackground(() -> {
            try {
                application.getBackend().profile().changePassword(current, replacement);
                return Boolean.TRUE;
            } finally {
                Arrays.fill(current, '\0');
                Arrays.fill(replacement, '\0');
            }
        }, done -> {
            changePasswordButton.setDisable(false);
            currentPassword.clear();
            newPassword.clear();
            newPasswordConfirm.clear();
            Banners.show(passwordMessage, "Password changed. Your other sessions were signed out.",
                    Banners.Kind.SUCCESS);
        }, failure -> {
            changePasswordButton.setDisable(false);
            currentPassword.clear();
            if (failure instanceof IllegalArgumentException) {
                Banners.show(passwordMessage, failure.getMessage(), Banners.Kind.DANGER);
            } else {
                LOGGER.log(Level.WARNING, "Could not change the password: {0}", failure.getMessage());
                Banners.show(passwordMessage, "Could not change the password: " + failure.getMessage(),
                        Banners.Kind.DANGER);
            }
        });
    }

    private void showMessage(String text, Banners.Kind kind) {
        Banners.show(message, text, kind);
    }

    /**
     * Goes back to the map without saving (the Cancel button)
     */
    @FXML
    private void backToRegPressed() {
        application.gotoApp();
    }

    /**
     * Goes back when ENTER is pressed on the Cancel button
     * @param event the key event
     */
    @FXML
    private void backKeyPressed(KeyEvent event) {
        if (event.getCode() == KeyCode.ENTER) {
            event.consume();
            backToRegPressed();
        }
    }

    /**
     * Saves when ENTER is pressed on the save button
     * @param event the key event
     */
    @FXML
    private void saveEntered(KeyEvent event) {
        if (event.getCode() == KeyCode.ENTER) {
            event.consume();
            savePressed();
        }
    }
}

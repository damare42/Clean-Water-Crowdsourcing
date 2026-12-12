package controller;

import fxapp.Main;
import javafx.collections.FXCollections;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import model.Account;
import model.GeoPoint;
import model.Validation;
import model.WaterSourceCondition;
import model.WaterSourceReport;
import model.WaterSourceType;
import model.persistence.DataAccessException;
import model.service.PermissionDeniedException;

import java.net.URL;
import java.time.ZonedDateTime;
import java.util.ResourceBundle;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Created by Sean on 10/6/2016.
 * A Controller class to handle the Water Source Report form
 */
public class WaterSourceReportController implements Initializable, Page {
    private static final Logger LOGGER = Logger.getLogger(WaterSourceReportController.class.getName());

    private Main application;
    /** True while the report is being filed (server mode), so a second click does not file it twice. */
    private boolean submitting;
    /** The Submit button's text, and its text while a report is being filed. */
    private static final String SUBMIT = "Submit report";
    private static final String SENDING = "Sending\u2026";
    /** The Submit button (fx:id submitReport; its action is {@link #submitReport()}). */
    @FXML
    private Button submitReport;
    @FXML
    private Label username;
    @FXML
    private Label date;
    @FXML
    private Label time;
    @FXML
    private Label number;
    @FXML
    private ComboBox<WaterSourceType> type;
    @FXML
    private ComboBox<WaterSourceCondition> condition;
    @FXML
    private TextField latitude;
    @FXML
    private TextField longitude;
    @FXML
    private Label errorMessage;

    private final FieldErrors fieldErrors = new FieldErrors();

    /**
     * Setup the main application link so we can call methods there
     * @param application the reference to the FX Application instance
     */
    @Override
    public void setApp(Main application) {
        this.application = application;
        username.setText(application.getLoggedAccount().getId());
        try {
            number.setText(Pages.numberText(application.getBackend().sourceReports()
                    .nextNumber(application.getLoggedAccount())));
        } catch (DataAccessException e) {
            LOGGER.log(Level.SEVERE, "Could not read the next report number", e);
            number.setText("?");
        } catch (PermissionDeniedException e) {
            LOGGER.log(Level.WARNING, "Not allowed to see the next report number: {0}", e.getMessage());
            number.setText("?");
        }
    }

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        type.setItems(FXCollections.observableArrayList(WaterSourceType.values()));
        condition.setItems(FXCollections.observableArrayList(WaterSourceCondition.values()));
        ZonedDateTime now = ZonedDateTime.now();
        date.setText(WaterSourceReport.DATE_FORMAT.format(now));
        time.setText(WaterSourceReport.TIME_FORMAT.format(now));
        fieldErrors.on(Validation.MSG_INVALID_LATITUDE, latitude)
                .on(Validation.MSG_INVALID_LONGITUDE, longitude)
                .on(Validation.MSG_TYPE_REQUIRED, type)
                .on(Validation.MSG_CONDITION_REQUIRED, condition);
    }

    /**
     * Goes back to the map without saving.
     */
    @FXML
    private void backButtonPressed() {
        application.gotoApp();
    }

    /**
     * Validates and stores the report, or shows the first validation error.
     */
    @FXML
    private void submitReport() {
        if (submitting) {
            return;
        }
        double lat;
        double lng;
        try {
            lat = Validation.parseLatitude(latitude.getText());
            lng = Validation.parseLongitude(longitude.getText());
        } catch (IllegalArgumentException e) {
            showError(e.getMessage());
            return;
        }
        WaterSourceType chosenType = type.getValue();
        WaterSourceCondition chosenCondition = condition.getValue();
        Account reporter = application.getLoggedAccount();
        setSubmitting(true);
        try {
            application.load(() -> application.getBackend().sourceReports().submit(
                    reporter, lat, lng, chosenType, chosenCondition), report -> {
                        setSubmitting(false);
                        if (application.isShowing(this)) {
                            application.gotoApp();
                        }
                        application.showToast("Report #" + report.getReportNumber() + " submitted");
                    }, error -> {
                        setSubmitting(false);
                        if (error instanceof IllegalArgumentException || error instanceof PermissionDeniedException) {
                            showError(error.getMessage());
                        } else {
                            LOGGER.log(Level.SEVERE, "Could not save the report", error);
                            showError("Could not save the report: " + error.getMessage());
                        }
                    });
        } catch (RuntimeException e) {
            // An unexpected error on this computer: the form stays usable.
            setSubmitting(false);
            throw e;
        }
    }

    /** While a report is being filed the Submit button says so and cannot be pressed again. */
    private void setSubmitting(boolean busy) {
        submitting = busy;
        submitReport.setDisable(busy);
        submitReport.setText(busy ? SENDING : SUBMIT);
    }

    /**
     * Opens a map to choose the location and fills the latitude and longitude fields
     * with the chosen point. The fields can still be typed in as well.
     */
    @FXML
    private void pickOnMapPressed() {
        application.pickLocation(GeoPoint.tryParse(latitude.getText(), longitude.getText()))
                .ifPresent(point -> {
                    latitude.setText(point.formattedLatitude());
                    longitude.setText(point.formattedLongitude());
                });
    }

    private void showError(String text) {
        Banners.show(errorMessage, text, Banners.Kind.DANGER);
        fieldErrors.show(text);
    }
}

package controller;

import fxapp.Main;
import javafx.collections.FXCollections;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import model.Account;
import model.client.LogEntry;
import model.service.PermissionDeniedException;

import java.net.URL;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.ResourceBundle;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The administrator's view of the security log, newest event first. On a server the log
 * comes in pages: "Load older" adds the next older one (keyset paging, so no event is shown
 * twice or skipped while new ones are written), and the client address column is shown.
 */
public class SecurityLogController implements Initializable, Page {
    private static final Logger LOGGER = Logger.getLogger(SecurityLogController.class.getName());
    /** Format of the time column, e.g. 2016/10/11 09:05:07. */
    static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss");

    private final ZoneId zone = ZoneId.systemDefault();
    private Main application;
    /** Passed for the next older page; null when the oldest event is shown. */
    private Long nextBefore;
    /** True while a page is being loaded. */
    private boolean loading;

    @FXML
    private TableView<LogEntry> eventTable;
    @FXML
    private TableColumn<LogEntry, Long> sequenceColumn;
    @FXML
    private TableColumn<LogEntry, Instant> timeColumn;
    @FXML
    private TableColumn<LogEntry, LogEntry> typeColumn;
    @FXML
    private TableColumn<LogEntry, String> actorColumn;
    @FXML
    private TableColumn<LogEntry, String> subjectColumn;
    @FXML
    private TableColumn<LogEntry, String> addressColumn;
    @FXML
    private TableColumn<LogEntry, String> detailColumn;
    @FXML
    private Button refreshButton;
    @FXML
    private Button loadOlderButton;
    @FXML
    private Label message;

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        Tables.column(sequenceColumn, LogEntry::sequence, Object::toString);
        Tables.column(timeColumn, LogEntry::occurredAt, t -> TIME_FORMAT.format(t.atZone(zone)));
        Tables.badgeColumn(typeColumn, Function.identity(), LogEntry::label, Badges::styleOf);
        typeColumn.setComparator(Comparator.comparing(LogEntry::label));
        Tables.column(actorColumn, LogEntry::actor, Tables::revealInvisible);
        Tables.column(subjectColumn, LogEntry::subject, Tables::revealInvisible);
        Tables.column(addressColumn, LogEntry::address, Function.identity());
        // Details can be long: they wrap (the row grows) rather than being cut off.
        Tables.wrappingColumn(detailColumn, LogEntry::detail, Tables::revealInvisible);
        Tables.style(eventTable);
        eventTable.setItems(FXCollections.observableArrayList());
        showLoadOlder(false);
    }

    @Override
    public void setApp(Main application) {
        this.application = application;
        addressColumn.setVisible(application.getBackend().isRemote());
        refreshPressed();
    }

    /**
     * Loads the newest events again.
     */
    @FXML
    private void refreshPressed() {
        loadPage(null);
    }

    /**
     * Adds the next older events.
     */
    @FXML
    private void loadOlderPressed() {
        if (nextBefore != null) {
            loadPage(nextBefore);
        }
    }

    private void loadPage(Long before) {
        if (loading) {
            return;
        }
        Account viewer = application.getLoggedAccount();
        setLoading(true);
        javafx.scene.Node emptyPlaceholder = eventTable.getPlaceholder();
        if (before == null && application.getBackend().isRemote() && eventTable.getItems().isEmpty()) {
            eventTable.setPlaceholder(new Label("Loading…"));
        }
        application.load(() -> application.getBackend().securityLog().newestFirst(viewer, before), page -> {
            setLoading(false);
            eventTable.setPlaceholder(emptyPlaceholder);
            if (before == null) {
                eventTable.getItems().setAll(page.items());
                eventTable.getSortOrder().clear();
            } else {
                eventTable.getItems().addAll(page.items());
            }
            nextBefore = page.nextBefore();
            showLoadOlder(nextBefore != null);
        }, error -> {
            setLoading(false);
            eventTable.setPlaceholder(emptyPlaceholder);
            if (error instanceof PermissionDeniedException || error instanceof IllegalArgumentException) {
                showMessage(error.getMessage());
            } else {
                LOGGER.log(Level.SEVERE, "Could not load the security log", error);
                showMessage("Could not load the security log: " + error.getMessage());
            }
        });
    }

    private void setLoading(boolean busy) {
        loading = busy;
        refreshButton.setDisable(busy);
        loadOlderButton.setDisable(busy);
    }

    private void showLoadOlder(boolean more) {
        loadOlderButton.setVisible(more);
        loadOlderButton.setManaged(more);
    }

    private void showMessage(String text) {
        Banners.show(message, text, Banners.Kind.DANGER);
    }
}

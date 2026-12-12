package fxapp;


import controller.AppViewController;
import controller.LeafletMap;
import controller.CreateAdminController;
import controller.MapPickerController;
import controller.Page;
import controller.ProfileController;
import controller.ReportDetailsController;
import controller.ShellController;
import controller.WelcomeController;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.fxml.FXMLLoader;
import javafx.geometry.Rectangle2D;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.stage.Modality;
import javafx.stage.Screen;
import javafx.stage.Stage;
import model.Account;
import model.GeoPoint;
import model.Report;
import model.Validation;
import model.geo.ApproximateLocation;
import model.geo.LocationMode;
import model.client.Backend;
import model.client.LocalBackend;
import model.geo.LocationService;
import model.remote.RemoteBackend;
import model.remote.ServerConfig;
import model.remote.ServerConnection;
import model.remote.ServerEvents;
import model.persistence.DataAccessException;
import model.persistence.DatabaseLocation;
import model.service.PermissionDeniedException;

import java.io.IOException;
import java.net.URL;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * the main method of the application that deals with the creation of windows
 * and handling of the interactions between the views and the controllers
 * <p>
 * Administrator bootstrap: there is no way to register an administrator. Start the
 * app with {@code -D}{@value #BOOTSTRAP_ADMIN_PROPERTY}{@code =<id>} while no
 * administrator account exists, and a dialog asks for the details and password of
 * an administrator with that id. Once an administrator exists the property is
 * ignored (and a warning is logged).
 */
public class Main extends Application {
    private static final Logger LOGGER = Logger.getLogger(Main.class.getName());
    /** System property that asks for the first administrator to be created at start-up. */
    public static final String BOOTSTRAP_ADMIN_PROPERTY = "cwc.bootstrapAdmin";
    /** Pages shown inside the signed-in shell (FXML resources). */
    public static final String PAGE_MAP = "/view/appview.fxml";
    public static final String PAGE_PROFILE = "/view/ProfilePage.fxml";
    public static final String PAGE_SOURCE_REPORT = "/view/WaterSourceReport.fxml";
    public static final String PAGE_SOURCE_LIST = "/view/WSRViewer.fxml";
    public static final String PAGE_PURITY_REPORT = "/view/PurityReport.fxml";
    public static final String PAGE_PURITY_LIST = "/view/PurityList.fxml";
    public static final String PAGE_PURITY_HISTORY = "/view/PurityHistory.fxml";
    public static final String PAGE_ACCOUNTS = "/view/AdminAccounts.fxml";
    public static final String PAGE_SECURITY_LOG = "/view/SecurityLog.fxml";
    private static final String SHELL = "/view/AppShell.fxml";
    private static final String PAGE_WELCOME = "/view/WelcomePage.fxml";
    private static final String PAGE_REGISTRATION = "/view/RegisterPage.fxml";
    /** Setting (this computer): where reports were kept last, {@value #LOCAL} or {@value #SERVER}. */
    static final String SETTING_MODE = "connection.mode";
    /** Setting (this computer): the last server address used (not secret; never a token). */
    static final String SETTING_SERVER_URL = "connection.serverUrl";
    private static final String LOCAL = "local";
    private static final String SERVER = "server";
    /** The main window's title. */
    public static final String APP_TITLE = "Clean Water Crowdsourcing";
    /** the main container for the application window */
    private Stage stage;
    private AppContext context;
    /**
     * Where accounts and reports are: this computer (the context's database) or a server.
     * Volatile: background work checks that its backend is still the current one.
     */
    private volatile Backend backend;
    /** The server last chosen or given with -Dcwc.server.url, if any. */
    private ServerConfig knownServer;
    /** The page shown in the shell, so "Retry" can show it again. */
    private String currentPage;
    /** The welcome page while it is shown, for notices such as "your session has ended". */
    private WelcomeController welcomePage;
    private Account loggedAccount;
    /** Answers to server requests from an ended session are dropped (see {@link #load}). */
    private final SessionGeneration session = new SessionGeneration();
    /** The controller of the page shown in the shell, if any. */
    private Page shownPage;
    /** The sidebar frame of the signed-in pages; null while nobody is signed in. */
    private ShellController shell;
    /**
     * Runs the current backend's slow work (password hashing, server requests) off the FX
     * thread, one job at a time and in order, so a sign-out always runs before the next
     * sign-in. Each backend has its own: when another backend is chosen, the old one's
     * queue finishes (its answers are dropped) and then signs out, without delaying the new one.
     */
    private ExecutorService background;
    /**
     * Runs location lookups (network calls of a few seconds at most), so they never
     * queue up behind password hashing.
     */
    private ExecutorService locationLookups;
    /** The approximate location of this computer for the current session, if known. */
    private ApproximateLocation sessionLocation;
    /** Counts lookups; a result is only used if no newer lookup was started since. */
    private long locationGeneration;
    /** True while a lookup started by "Locate me" runs. */
    private boolean locating;
    /** The map page while it is shown, so location results can be drawn on it. */
    private AppViewController currentMap;
    private static final double MINIMUM_WINDOW_WIDTH = 960.0;
    private static final double MINIMUM_WINDOW_HEIGHT = 640.0;
    private static final double INITIAL_WINDOW_WIDTH = 1280.0;
    private static final double INITIAL_WINDOW_HEIGHT = 800.0;
    private static final double PICKER_MIN_WIDTH = 600.0;
    private static final double PICKER_MIN_HEIGHT = 420.0;
    /** The window never starts larger than this share of the screen. */
    private static final double MAXIMUM_SCREEN_SHARE = 0.9;

    @Override
    public void start(Stage primaryStage) {
        Theme.install();
        if (context == null && !openContext()) {
            Platform.exit();
            return;
        }
        if (backend == null) {
            backend = initialBackend();
        }
        background = newBackgroundWorker();
        locationLookups = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "cwc-location");
            thread.setDaemon(true);
            return thread;
        });
        try {
            stage = primaryStage;
            stage.setTitle(title());
            Rectangle2D screen = Screen.getPrimary().getVisualBounds();
            stage.setMinWidth(Math.min(MINIMUM_WINDOW_WIDTH, screen.getWidth()));
            stage.setMinHeight(Math.min(MINIMUM_WINDOW_HEIGHT, screen.getHeight()));
            gotoWelcome();
            primaryStage.show();
        } catch (Exception ex) {
            LOGGER.log(Level.SEVERE, "Could not load scene", ex);
        }
        bootstrapAdministratorIfRequested();
    }

    /**
     * Shows the dialog that creates the first administrator if the
     * {@value #BOOTSTRAP_ADMIN_PROPERTY} system property is set and no administrator
     * exists yet.
     */
    private void bootstrapAdministratorIfRequested() {
        String id = System.getProperty(BOOTSTRAP_ADMIN_PROPERTY);
        if (id == null || id.isBlank()) {
            return;
        }
        try {
            if (context.getAuthService().hasAdministrator()) {
                LOGGER.log(Level.WARNING, "Ignoring -D{0}: an administrator account already exists",
                        BOOTSTRAP_ADMIN_PROPERTY);
                return;
            }
        } catch (DataAccessException e) {
            LOGGER.log(Level.SEVERE, "Could not check for an administrator account", e);
            return;
        }
        if (!Validation.isValidId(id)) {
            LOGGER.log(Level.WARNING, "Ignoring -D{0}: {1}",
                    new Object[]{BOOTSTRAP_ADMIN_PROPERTY, Validation.MSG_INVALID_ID});
            return;
        }
        showCreateAdministratorDialog(Validation.normalizeId(id));
    }

    /**
     * Shows the dialog that creates the first administrator and waits until it is closed.
     * @param id the id of the administrator
     * @return the created administrator, or empty if none was created
     */
    public Optional<Account> showCreateAdministratorDialog(String id) {
        try {
            FXMLLoader loader = load("/view/CreateAdmin.fxml");
            Stage dialog = dialogStage(loader.getRoot(), "Create administrator");
            CreateAdminController controller = loader.getController();
            controller.setUp(this, dialog, id);
            dialog.showAndWait();
            controller.getCreated().ifPresent(admin -> {
                Alert done = new Alert(Alert.AlertType.INFORMATION,
                        "The administrator account " + admin.getId() + " was created. You can log in now.");
                done.setHeaderText("Administrator created");
                done.initOwner(stage);
                Theme.style(done);
                done.show();
            });
            return controller.getCreated();
        } catch (IOException e) {
            LOGGER.log(Level.SEVERE, "Could not load the administrator dialog", e);
            return Optional.empty();
        }
    }

    /**
     * Opens the database. On any failure (bad path, unreadable file, missing native
     * SQLite library, ...) shows an error and returns false.
     */
    private boolean openContext() {
        DatabaseLocation location = null;
        try {
            location = DatabaseLocation.fromSystemProperties();
            context = AppContext.open(location);
            return true;
        } catch (RuntimeException | LinkageError e) {
            String where = location == null ? "" : " at " + location;
            LOGGER.log(Level.SEVERE, "Could not open the database" + where, e);
            Alert alert = new Alert(Alert.AlertType.ERROR,
                    "Could not open the database" + where + ".\n" + e.getMessage());
            alert.setHeaderText(APP_TITLE + " cannot start");
            Theme.style(alert);
            alert.showAndWait();
            return false;
        }
    }

    /**
     * Stops background work and closes the database when the application exits.
     */
    @Override
    public void stop() {
        session.next();
        if (background != null) {
            // Queued requests are no longer wanted; the sign-out below still runs.
            background.shutdownNow();
            background = null;
        }
        if (backend != null) {
            closeBackend(backend);
            backend = null;
        }
        if (locationLookups != null) {
            locationLookups.shutdownNow();
            locationLookups = null;
        }
        forgetLocation();
        if (context != null) {
            context.close();
            context = null;
        }
    }

    /**
     * @return the app's services on this computer (the local database; also used in server
     *         mode for this computer's own settings)
     */
    public AppContext getContext() {
        return context;
    }

    /**
     * @return where accounts and reports are: this computer or a server
     */
    public Backend getBackend() {
        if (backend == null) {
            backend = initialBackend();
        }
        return backend;
    }

    /**
     * @return the server last used or given with -Dcwc.server.url, if any
     */
    public Optional<ServerConfig> knownServer() {
        return Optional.ofNullable(knownServer);
    }

    /**
     * The mode at start-up: the server given with {@code -Dcwc.server.url}, otherwise the
     * mode and server remembered on this computer, otherwise "This computer only".
     */
    private Backend initialBackend() {
        Optional<ServerConfig> given = ServerConfig.fromSystemProperties();
        Optional<String> remembered = Optional.empty();
        String mode = LOCAL;
        try {
            remembered = context.getSettings().get(SETTING_SERVER_URL);
            mode = context.getSettings().get(SETTING_MODE).orElse(LOCAL);
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "Could not read the remembered server", e);
        }
        if (given.isPresent()) {
            knownServer = given.get();
            return remoteBackend(knownServer);
        }
        try {
            knownServer = remembered.map(ServerConfig::parse).orElse(null);
        } catch (IllegalArgumentException e) {
            LOGGER.log(Level.WARNING, "Ignoring the remembered server address: {0}", e.getMessage());
        }
        if (SERVER.equals(mode) && knownServer != null) {
            return remoteBackend(knownServer);
        }
        return new LocalBackend(context);
    }

    private Backend remoteBackend(ServerConfig server) {
        ConnectionEvents events = new ConnectionEvents();
        RemoteBackend remote = new RemoteBackend(new ServerConnection(server, ServerConnection.newClient(), events,
                AppContext.USER_AGENT));
        events.owner = remote;
        return remote;
    }

    private static ExecutorService newBackgroundWorker() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "cwc-background");
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * Uses this computer's database ("This computer only") from now on, and remembers it.
     * Only while nobody is signed in.
     */
    public void useLocalMode() {
        switchBackend(new LocalBackend(context), LOCAL);
    }

    /**
     * Uses a server from now on, and remembers it. Only while nobody is signed in.
     *
     * @param server the server
     */
    public void useServer(ServerConfig server) {
        knownServer = server;
        switchBackend(remoteBackend(server), SERVER);
    }

    private void switchBackend(Backend next, String mode) {
        session.next();
        Backend old = backend;
        ExecutorService oldWorker = background;
        backend = next;
        if (oldWorker != null) {
            background = newBackgroundWorker();
            retire(old, oldWorker);
        } else if (old != null) {
            closeBackend(old);
        }
        try {
            context.getSettings().put(SETTING_MODE, mode);
            if (knownServer != null) {
                context.getSettings().put(SETTING_SERVER_URL, knownServer.url());
            }
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "Could not remember the mode", e);
        }
        if (stage != null) {
            stage.setTitle(title());
        }
        LOGGER.log(Level.INFO, "Reports are now kept: {0}", backend.describe());
    }

    /**
     * Ends a backend that is no longer used: its sign-out is queued after its pending work,
     * which then finishes on its own (the answers are dropped, see {@link #runInBackground}).
     */
    private static void retire(Backend old, ExecutorService worker) {
        if (old != null) {
            worker.execute(old::close);
        }
        worker.shutdown();
    }

    /**
     * Ends a backend's session without waiting long for a server (at most 2 seconds).
     */
    private static void closeBackend(Backend old) {
        if (!old.isRemote()) {
            old.close();
            return;
        }
        Thread closer = new Thread(old::close, "cwc-sign-out");
        closer.setDaemon(true);
        closer.start();
        try {
            closer.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String title() {
        return backend != null && backend.isRemote() ? APP_TITLE + " \u2013 " + backend.describe() : APP_TITLE;
    }

    /**
     * What one server connection tells the app; hands everything to the UI thread, and drops
     * it there unless that connection's backend is still the current one (a late answer from
     * a server no longer used must not end the new session or show its banner).
     */
    private final class ConnectionEvents implements ServerEvents {
        /** The backend of the connection; set once it exists. */
        private volatile Backend owner;

        private void onFxThread(Runnable action) {
            Platform.runLater(() -> {
                if (owner != null && owner == backend) {
                    action.run();
                } else {
                    LOGGER.log(Level.FINE, "Dropped an event from a server connection no longer used");
                }
            });
        }

        @Override
        public void sessionEnded(String message) {
            onFxThread(() -> Main.this.sessionEnded(message));
        }

        @Override
        public void serverUnavailable(String message) {
            onFxThread(() -> {
                if (shell != null) {
                    shell.showServerProblem(message, Main.this::retryPage);
                }
            });
        }

        @Override
        public void serverAvailable() {
            onFxThread(() -> {
                if (shell != null) {
                    shell.hideServerProblem();
                }
            });
        }
    }

    /**
     * The server ended the session (expired, banned, deleted, password changed elsewhere):
     * back to the sign-in page with the server's message.
     */
    private void sessionEnded(String message) {
        if (loggedAccount == null && shell == null) {
            return;
        }
        loggedAccount = null;
        session.next();
        forgetLocation();
        gotoWelcome();
        if (welcomePage != null) {
            welcomePage.showNotice(message);
        }
    }

    /** Shows the current page again (the "Retry" of the server-problem banner). */
    private void retryPage() {
        if (loggedAccount != null && currentPage != null) {
            showPage(currentPage);
        }
    }

    /**
     * A method to get the account of the user who logged in
     * @return the account of the user who logged in
     */
    public Account getLoggedAccount() { return loggedAccount;}

    /**
     * Runs work on the current backend's background thread in a {@link Task}. Exactly one of
     * the callbacks is then called on the FX thread, unless another backend is chosen before
     * the work starts: then it is skipped and neither is called.
     *
     * @param work the work; must not touch the UI
     * @param onSuccess gets the result of the work
     * @param onFailure gets the exception the work threw
     * @param <T> the result type
     */
    public <T> void runInBackground(Callable<T> work, Consumer<T> onSuccess,
                                    Consumer<Throwable> onFailure) {
        Backend owner = backend;
        Task<T> task = new Task<>() {
            @Override
            protected T call() throws Exception {
                if (owner != backend) {
                    // Another backend was chosen since: this work belongs to the old one, and
                    // must not run against the new one. Neither callback runs.
                    cancel(false);
                    return null;
                }
                return work.call();
            }
        };
        task.setOnSucceeded(e -> onSuccess.accept(task.getValue()));
        task.setOnFailed(e -> onFailure.accept(task.getException()));
        background.execute(task);
    }

    /**
     * Runs a request to where the reports are kept. On this computer it runs at once, as the
     * pages always did. On a server it runs off the UI thread (the window never waits for the
     * network), and the answer is dropped if the session ended meanwhile (signed out, ended
     * by the server, another server chosen, the app closed, or signed in again); otherwise
     * exactly one callback is then called on the FX thread.
     * <p>
     * On this computer only the errors the pages explain (wrong input, no permission, the
     * database failed) go to {@code onFailure}; any other exception is a bug and is thrown on.
     *
     * @param work the request; must not touch the UI
     * @param onSuccess gets its result
     * @param onFailure gets the exception it threw
     * @param <T> the result type
     */
    public <T> void load(Supplier<T> work, Consumer<T> onSuccess, Consumer<Throwable> onFailure) {
        if (!getBackend().isRemote()) {
            T result;
            try {
                result = work.get();
            } catch (IllegalArgumentException | PermissionDeniedException | DataAccessException e) {
                onFailure.accept(e);
                return;
            }
            onSuccess.accept(result);
            return;
        }
        long asked = session.current();
        runInBackground(work::get, session.onlyIn(asked, onSuccess), session.onlyIn(asked, onFailure));
    }

    /**
     * @param page a page's controller
     * @return true if that page is the one shown in the shell now
     */
    public boolean isShowing(Page page) {
        return page != null && page == shownPage && shell != null;
    }

    /**
     * Shows a page inside the signed-in shell (sidebar and user menu) and sets it up.
     * @param fxml the page's FXML resource, one of the {@code PAGE_*} names
     * @return the page's controller, or empty if the page could not be loaded
     */
    private <C extends Page> Optional<C> showPage(String fxml) {
        if (loggedAccount == null) {
            // Nobody is signed in (e.g. a late answer after signing out): never a shell
            // without an account; the sign-in page instead.
            LOGGER.log(Level.WARNING, "Not showing {0}: nobody is signed in", fxml);
            gotoWelcome();
            return Optional.empty();
        }
        currentMap = null;
        currentPage = fxml;
        shownPage = null;
        try {
            if (shell == null || shell.getAccount() != loggedAccount) {
                FXMLLoader shellLoader = load(SHELL);
                shell = shellLoader.getController();
                shell.setUp(this, loggedAccount);
                setSceneRoot(shellLoader.getRoot());
            }
            FXMLLoader loader = load(fxml);
            shell.showPage(loader.getRoot(), fxml);
            layOut(stage.getScene().getRoot());
            C page = loader.getController();
            shownPage = page;
            page.setApp(this);
            return Optional.of(page);
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.SEVERE, "Could not load page " + fxml, ex);
            return Optional.empty();
        }
    }

    /**
     * Shows a full-window page without the shell (welcome, registration) and sets it up.
     * @param fxml the page's FXML resource
     */
    private void showStandalonePage(String fxml) {
        try {
            shell = null;
            currentPage = null;
            shownPage = null;
            currentMap = null;
            FXMLLoader loader = load(fxml);
            setSceneRoot(loader.getRoot());
            Page page = loader.getController();
            welcomePage = page instanceof WelcomeController welcome ? welcome : null;
            page.setApp(this);
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.SEVERE, "Could not load page " + fxml, ex);
        }
    }

    /**
     * Updates the user menu after the signed-in account's profile changed.
     */
    public void accountChanged() {
        if (shell != null) {
            shell.showAccount(loggedAccount);
        }
    }

    /**
     * Shows a short confirmation ("toast") over the current signed-in page.
     * @param message the text to show
     */
    public void showToast(String message) {
        if (shell != null) {
            shell.showToast(message);
        }
    }

    /**
     * a method to send the app to the welcome screen
     */
    private void gotoWelcome() {
        showStandalonePage(PAGE_WELCOME);
    }

    /**
     * a method to send the app to the registration page
     */
    public void gotoRegistration() {
        showStandalonePage(PAGE_REGISTRATION);
    }

    /**
     * a method to send the app to the profile page
     */
    public void gotoProfile() {
        showPage(PAGE_PROFILE);
    }

    /**
     * a method to send the app to the map page
     */
    public void gotoApp() {
        showPage(PAGE_MAP);
    }

    /**
     * Shows the map page centred on a report, with its popup open.
     * @param report the report to show
     */
    public void showOnMap(Report report) {
        this.<AppViewController>showPage(PAGE_MAP)
                .ifPresent(appView -> appView.focusReport(report));
    }

    /**
     * a method to direct the program to the water source creation page
     */
    public void gotoWaterSourceReport() {
        showPage(PAGE_SOURCE_REPORT);
    }

    /**
     * a method to send the application to the Water Source Report Viewer page
     */
    public void gotoWSRViewer() {
        showPage(PAGE_SOURCE_LIST);
    }

    /**
     * Shows the water purity report form.
     */
    public void gotoPurityReport() {
        showPage(PAGE_PURITY_REPORT);
    }

    /**
     * Shows the list of water purity reports.
     */
    public void gotoPurityList() {
        showPage(PAGE_PURITY_LIST);
    }

    /**
     * Shows the purity history chart.
     */
    public void gotoPurityHistory() {
        showPage(PAGE_PURITY_HISTORY);
    }

    /**
     * Shows the administrator's account list.
     */
    public void gotoAccounts() {
        showPage(PAGE_ACCOUNTS);
    }

    /**
     * Shows the security log.
     */
    public void gotoSecurityLog() {
        showPage(PAGE_SECURITY_LOG);
    }

    /**
     * Logs in an account whose password has been checked and shows the app view.
     * @param account the account that logged in
     */
    public void loginSucceeded(Account account) {
        loggedAccount = account;
        session.next();
        gotoApp();
        requestLocation(false);
    }

    /**
     * Logs in a just-registered account and shows its profile page.
     * @param userId the id of the registered account
     * @return true if the account exists and was logged in, false otherwise
     */
    public boolean registrationLogging(String userId) {
        Optional<Account> account = getBackend().auth().registeredAccount(userId);
        if (account.isEmpty()) {
            return false;
        }
        loggedAccount = account.get();
        session.next();
        gotoProfile();
        requestLocation(false);
        return true;
    }

    /**
     * a method to confirm that the user has logged out of the app
     * @return whether or not the user has logged out of the app
     */
    public boolean accountLogout() {
        loggedAccount = null;
        session.next();
        if (backend != null && backend.isRemote() && background != null) {
            // Logging out on the server is a network call: not on the UI thread.
            Backend signedOut = backend;
            background.execute(() -> signedOut.auth().signOut());
        }
        forgetLocation();
        gotoWelcome();
        return true;
    }

    /**
     * Called by the map page once it is set up: draws the session's location on it.
     * @param map the map page
     */
    public void mapPageShown(AppViewController map) {
        currentMap = map;
        LocationService locations = context.getLocationService();
        if (locations.effectiveMode() == LocationMode.OFF) {
            map.showLocationOff();
        } else if (sessionLocation != null) {
            map.showUserLocation(sessionLocation, LeafletMap.Recenter.AUTO, locations.providerHost());
        } else {
            map.hideUserLocation();
        }
        map.setLocating(locating);
    }

    /**
     * "Locate me": looks the location up again (skipping the cache) and centres the
     * map on it.
     */
    public void locateMe() {
        requestLocation(true);
    }

    /**
     * Finds the approximate location of this computer in the background and draws it
     * on the map page when it arrives. Never blocks: a cached result is used at once,
     * a lookup runs on its own thread, and a result is dropped if the account has
     * logged out, or a newer lookup was started, in the meantime.
     *
     * @param force skip the cache and always centre the map ("Locate me")
     */
    private void requestLocation(boolean force) {
        long generation = ++locationGeneration;
        Account account = loggedAccount;
        LocationService locations = context.getLocationService();
        if (locations.effectiveMode() == LocationMode.OFF) {
            sessionLocation = null;
            setLocating(false);
            if (currentMap != null) {
                currentMap.showLocationOff();
            }
            return;
        }
        if (!force) {
            Optional<ApproximateLocation> cached = locations.cached();
            if (cached.isPresent()) {
                applyLocation(cached.get(), LeafletMap.Recenter.AUTO);
                return;
            }
        }
        setLocating(force);
        locationLookups.execute(() -> {
            Optional<ApproximateLocation> found;
            try {
                found = locations.locate(force);
            } catch (RuntimeException e) {
                LOGGER.log(Level.WARNING, "Could not find the approximate location", e);
                found = Optional.empty();
            }
            Optional<ApproximateLocation> result = found;
            Platform.runLater(() -> {
                if (generation != locationGeneration || loggedAccount != account || account == null) {
                    return;
                }
                setLocating(false);
                result.ifPresent(location -> applyLocation(location,
                        force ? LeafletMap.Recenter.FORCE : LeafletMap.Recenter.AUTO));
            });
        });
    }

    private void applyLocation(ApproximateLocation location, LeafletMap.Recenter recenter) {
        sessionLocation = location;
        if (currentMap != null) {
            currentMap.showUserLocation(location, recenter, context.getLocationService().providerHost());
        }
    }

    private void setLocating(boolean busy) {
        locating = busy;
        if (currentMap != null) {
            currentMap.setLocating(busy);
        }
    }

    /**
     * Forgets the session's location and drops any lookup still running (logout).
     */
    private void forgetLocation() {
        locationGeneration++;
        sessionLocation = null;
        locating = false;
    }

    /**
     * Called when the location setting changed: looks the location up again with the
     * new setting (or forgets it if locating is now off).
     */
    public void locationSettingChanged() {
        sessionLocation = null;
        if (loggedAccount != null) {
            requestLocation(false);
        }
    }

    /**
     * Shows the location setting (the Privacy section of the profile page).
     */
    public void gotoLocationSettings() {
        this.<ProfileController>showPage(PAGE_PROFILE).ifPresent(ProfileController::showPrivacy);
    }

    private static FXMLLoader load(String fxml) throws IOException {
        URL location = Main.class.getResource(fxml);
        if (location == null) {
            throw new IOException("FXML resource not found on classpath: " + fxml);
        }
        FXMLLoader loader = new FXMLLoader(location);
        loader.load();
        return loader;
    }

    /**
     * Makes a page the window's content. There is one scene for the whole session: pages
     * only replace its root, so the window keeps the size (and maximised state) the user
     * gave it.
     */
    private void setSceneRoot(Parent root) {
        Scene scene = stage.getScene();
        if (scene == null) {
            Rectangle2D screen = Screen.getPrimary().getVisualBounds();
            double width = Math.min(INITIAL_WINDOW_WIDTH, screen.getWidth() * MAXIMUM_SCREEN_SHARE);
            double height = Math.min(INITIAL_WINDOW_HEIGHT, screen.getHeight() * MAXIMUM_SCREEN_SHARE);
            stage.setScene(Theme.style(new Scene(root, width, height)));
        } else {
            scene.setRoot(root);
            layOut(root);
        }
    }

    /**
     * Styles and lays a new page out now rather than on the next pulse, so it is complete
     * (tables have their cells) as soon as navigation returns.
     */
    private static void layOut(Parent root) {
        root.applyCss();
        root.layout();
    }

    private Stage dialogStage(Parent root, String title) {
        Stage dialog = new Stage();
        dialog.setTitle(title);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.initOwner(stage);
        dialog.setScene(Theme.style(new Scene(root)));
        return dialog;
    }

    /**
     * Opens a window with all the details of a report. Does not wait for it to close.
     * @param report the report to show
     */
    public void showReportDetails(Report report) {
        if (loggedAccount == null) {
            return;
        }
        try {
            FXMLLoader loader = load("/view/ReportDetails.fxml");
            Stage dialog = dialogStage(loader.getRoot(), report.getTitle());
            ReportDetailsController controller = loader.getController();
            controller.setUp(this, dialog, report);
            dialog.show();
        } catch (IOException e) {
            LOGGER.log(Level.SEVERE, "Could not load the report details", e);
        }
    }

    /**
     * Lets the user pick a location on a map and waits until the window is closed.
     * @param initial the location to show first, if any
     * @return the chosen location, or empty if the user cancelled
     */
    public Optional<GeoPoint> pickLocation(Optional<GeoPoint> initial) {
        try {
            FXMLLoader loader = load("/view/MapPicker.fxml");
            Stage dialog = dialogStage(loader.getRoot(), "Pick a location");
            dialog.setResizable(true);
            dialog.setMinWidth(PICKER_MIN_WIDTH);
            dialog.setMinHeight(PICKER_MIN_HEIGHT);
            MapPickerController controller = loader.getController();
            controller.setUp(this, dialog, initial);
            dialog.showAndWait();
            return controller.getResult();
        } catch (IOException e) {
            LOGGER.log(Level.SEVERE, "Could not load the location picker", e);
            return Optional.empty();
        }
    }

    /**
     * Opens a web link (e.g. the map's attribution) in the system browser instead of
     * inside the app. Only http and https links are opened.
     * @param url the link
     */
    public void openExternalLink(String url) {
        String lower = url == null ? "" : url.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) {
            LOGGER.log(Level.WARNING, "Not opening link {0}", url);
            return;
        }
        getHostServices().showDocument(url);
    }

    /**
     * the method to starts the application
     * @param args any arguments that may be applied to the program
     */
    public static void main(String[] args) {
        launch(args);
    }
}

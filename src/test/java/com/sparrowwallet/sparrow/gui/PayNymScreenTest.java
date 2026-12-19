package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.paynym.PayNymClaim;
import com.sparrowwallet.sparrow.paynym.PayNymService;
import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Tools > PayNym through its real FXML and controller, with a stand-in directory and no Tor */
class PayNymScreenTest {
    private static final String MNEMONIC = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about";

    @BeforeAll
    static void startToolkit() throws Exception {
        JavaFXTestSupport.ensureStarted();
        javafx.application.Platform.setImplicitExit(false);
        onFx(() -> org.controlsfx.glyphfont.GlyphFontRegistry.register(new com.sparrowwallet.sparrow.glyphfont.FontAwesome5()));
    }

    /** Screens put in a scene by a test: taken out after it, so they stop hearing wallets open in later tests */
    private static final List<Screen> shown = new ArrayList<>();

    @AfterEach
    void restore() throws Exception {
        onFx(() -> shown.forEach(screen -> {
            if(screen.root().getScene() != null) {
                screen.root().getScene().setRoot(new javafx.scene.layout.Pane());
            }
        }));
        shown.clear();
        PayNymController.choose(null);
        PayNymController.viewedWallet = () -> null;
        PayNymController.walletSource = () -> List.of();
        PayNymController.claimSource = PayNymClaim::new;
        PayNymController.torRefusal = com.sparrowwallet.sparrow.net.TorOnly::refusal;
    }

    private static void onFx(Runnable action) throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        JavaFXTestSupport.runAndWait(() -> {
            try {
                action.run();
            } catch(Throwable t) {
                failure.set(t);
            }
        });
        if(failure.get() != null) {
            if(failure.get() instanceof AssertionError error) {
                throw error;
            }
            throw new AssertionError(failure.get());
        }
    }

    private static Wallet wallet() {
        try {
            Wallet wallet = new Wallet("main");
            wallet.setPolicyType(PolicyType.SINGLE);
            wallet.setScriptType(ScriptType.P2WPKH);
            wallet.getKeystores().add(Keystore.fromSeed(new DeterministicSeed(MNEMONIC, "", 0, DeterministicSeed.Type.BIP39),
                    ScriptType.P2WPKH.getDefaultDerivation()));
            wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE, ScriptType.P2WPKH, wallet.getKeystores(), 1));
            return wallet;
        } catch(Exception e) {
            throw new AssertionError(e);
        }
    }

    private record Screen(Parent root, Map<String, Object> ids) {
        @SuppressWarnings("unchecked")
        <T> T get(String id) {
            return (T) ids.get(id);
        }

        Label title() { return get("resultTitleLabel"); }
        Label detail() { return get("resultDetailLabel"); }
        Button claim() { return get("claimBtn"); }
        Button copyHandle() { return get("copyHandleBtn"); }
        TextArea code() { return get("paymentCodeField"); }
    }

    /** Loads the screen; requests run in place, and their answers land on the FX thread before the next onFx */
    private static Screen load(List<Wallet> wallets, PayNymClaim.Directory directory, String torRefusal) throws Exception {
        PayNymController.walletSource = () -> wallets;
        PayNymController.claimSource = () -> new PayNymClaim(directory);
        PayNymController.torRefusal = () -> torRefusal;
        PayNymController.background = Runnable::run;
        AtomicReference<Screen> screen = new AtomicReference<>();
        onFx(() -> {
            try {
                FXMLLoader loader = new FXMLLoader(PayNymController.class.getResource("paynym.fxml"));
                Parent root = loader.load();
                screen.set(new Screen(root, loader.getNamespace()));
            } catch(IOException e) {
                throw new AssertionError(e);
            }
        });
        return screen.get();
    }

    /** A small PNG, standing in for the picture paynym.rs draws */
    static byte[] png() {
        try {
            java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(60, 60, java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch(IOException e) {
            throw new AssertionError(e);
        }
    }

    /** A directory whose answers come from post, and which has a picture for every code it is asked about */
    private static PayNymClaim.Directory withPicture(PayNymClaim.Directory post, List<String> asked) {
        return new PayNymClaim.Directory() {
            @Override
            public Map<String, Object> post(String path, Map<String, String> headers, Map<String, Object> body) throws IOException {
                return post.post(path, headers, body);
            }

            @Override
            public byte[] avatar(String code) {
                asked.add(code);
                return png();
            }
        };
    }

    private static boolean pictureShown(Screen s) {
        javafx.scene.Node box = s.get("avatarBox");
        javafx.scene.image.ImageView view = s.get("avatarView");
        return box.isVisible() && box.isManaged() && view.getImage() != null && !view.getImage().isError();
    }

    private static Map<String, Object> listed(Wallet wallet, boolean claimed) {
        return Map.of("nymID", "nymid123", "nymName", "frosty-river-42",
                "codes", List.of(Map.of("code", wallet.getPaymentCode().toString(), "claimed", claimed, "segwit", true)));
    }

    @Test
    void withNoWalletItSaysWhyAndCannotClaim() throws Exception {
        Screen s = load(List.of(), (path, headers, body) -> fail("nothing is asked"), null);
        onFx(() -> {
            assertTrue(s.claim().isDisabled());
            Label why = s.get("noWalletLabel");
            assertTrue(why.isVisible());
            assertTrue(why.getText().contains("seed"));
            assertFalse(((ComboBox<?>)s.get("walletCombo")).isVisible());
        });
    }

    /** Puts the screen in a window's scene, as Tools does, so it hears wallets open and close */
    private static void onScreen(Screen s) throws Exception {
        shown.add(s);
        onFx(() -> new javafx.scene.Scene(s.root()));
    }

    /** What Ashigaru posts when a wallet opens or closes; the screen reads the list from walletSource */
    private static void walletsChanged(List<Wallet> now) throws Exception {
        PayNymController.walletSource = () -> now;
        com.sparrowwallet.sparrow.EventManager.get().post(new com.sparrowwallet.sparrow.event.OpenWalletsEvent(null, List.of()));
        onFx(() -> {});
    }

    @Test
    void aWalletOpenedWhileTheScreenShowsAppearsInIt() throws Exception {
        Wallet wallet = wallet();
        List<String> paths = new ArrayList<>();
        Screen s = load(List.of(), withPicture((path, headers, body) -> {
            paths.add(path);
            return listed(wallet, true);
        }, new ArrayList<>()), null);
        onScreen(s);
        onFx(() -> assertEquals("No wallet to show", s.title().getText()));

        walletsChanged(List.of(wallet));
        onFx(() -> {
            assertFalse(((Label)s.get("noWalletLabel")).isVisible());
            assertTrue(((ComboBox<?>)s.get("walletCombo")).isVisible());
            assertEquals(wallet, ((ComboBox<?>)s.get("walletCombo")).getValue());
            assertEquals(wallet.getPaymentCode().toString(), s.code().getText());
            assertEquals("+frosty-river-42", s.title().getText());
            assertTrue(pictureShown(s));
        });
        assertEquals(List.of("/api/v1/nym"), paths);

        //Closed again: back to saying why there is nothing to show
        walletsChanged(List.of());
        onFx(() -> {
            assertEquals("No wallet to show", s.title().getText());
            assertTrue(((Label)s.get("noWalletLabel")).isVisible());
            assertTrue(s.claim().isDisabled());
            assertFalse(pictureShown(s));
            assertTrue(s.code().getText().isEmpty());
        });
    }

    @Test
    void anotherWalletOpeningKeepsTheChosenOneWithoutAskingAgain() throws Exception {
        Wallet first = wallet();
        Wallet second = wallet();
        second.setName("second");
        List<String> paths = new ArrayList<>();
        Screen s = load(List.of(first), withPicture((path, headers, body) -> {
            paths.add(path);
            return listed(first, true);
        }, new ArrayList<>()), null);
        onScreen(s);
        assertEquals(1, paths.size());

        walletsChanged(List.of(second, first));
        onFx(() -> assertSame(first, ((ComboBox<?>)s.get("walletCombo")).getValue()));
        assertEquals(1, paths.size(), "the chosen wallet is not looked up again");
    }

    @Test
    void theClaimLinkChoosesItsWalletWhenTheScreenOpens() throws Exception {
        Wallet first = wallet();
        first.setName("first");
        Wallet second = wallet();
        second.setName("second");
        //Another wallet of the same seed would share its code, so the second gets one of its own
        second.getKeystores().clear();
        second.getKeystores().add(Keystore.fromSeed(new DeterministicSeed("legal winner thank year wave sausage worth useful legal winner thank yellow", "", 0, DeterministicSeed.Type.BIP39),
                ScriptType.P2WPKH.getDefaultDerivation()));
        second.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE, ScriptType.P2WPKH, second.getKeystores(), 1));
        List<String> codes = new ArrayList<>();
        PayNymController.choose(second);
        Screen s = load(List.of(first, second), withPicture((path, headers, body) -> {
            codes.add((String)body.get("nym"));
            return listed(second, false);
        }, new ArrayList<>()), null);
        onScreen(s);
        onFx(() -> assertSame(second, ((ComboBox<?>)s.get("walletCombo")).getValue()));
        assertEquals(List.of(second.getPaymentCode().toString()), codes, "only the chosen wallet is looked up");

        //Used up: the next visit starts on the first wallet again
        Screen again = load(List.of(first, second), withPicture((path, headers, body) -> listed(first, true), new ArrayList<>()), null);
        onFx(() -> assertSame(first, ((ComboBox<?>)again.get("walletCombo")).getValue()));
    }

    @Test
    void theScreenStartsOnTheWalletBeingViewed() throws Exception {
        Wallet first = wallet();
        Wallet second = otherWallet();
        List<String> codes = new ArrayList<>();
        PayNymController.viewedWallet = () -> second;
        Screen s = load(List.of(first, second), withPicture((path, headers, body) -> {
            codes.add((String)body.get("nym"));
            return listed(second, true);
        }, new ArrayList<>()), null);
        onFx(() -> assertSame(second, ((ComboBox<?>)s.get("walletCombo")).getValue()));
        assertEquals(List.of(second.getPaymentCode().toString()), codes, "only the viewed wallet is looked up");
    }

    @Test
    void aViewedWalletThatIsNotListedFallsBackToTheFirst() throws Exception {
        Wallet first = wallet();
        Wallet notListed = otherWallet();
        PayNymController.viewedWallet = () -> notListed;
        Screen s = load(List.of(first), withPicture((path, headers, body) -> listed(first, true), new ArrayList<>()), null);
        onFx(() -> assertSame(first, ((ComboBox<?>)s.get("walletCombo")).getValue()));
    }

    /** A wallet of another seed, so its payment code differs from wallet()'s */
    private static Wallet otherWallet() {
        try {
            Wallet wallet = new Wallet("other");
            wallet.setPolicyType(PolicyType.SINGLE);
            wallet.setScriptType(ScriptType.P2WPKH);
            wallet.getKeystores().add(Keystore.fromSeed(new DeterministicSeed("legal winner thank year wave sausage worth useful legal winner thank yellow", "", 0, DeterministicSeed.Type.BIP39),
                    ScriptType.P2WPKH.getDefaultDerivation()));
            wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE, ScriptType.P2WPKH, wallet.getKeystores(), 1));
            return wallet;
        } catch(Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void theClaimLinkSwitchesAScreenAlreadyShowing() throws Exception {
        Wallet first = wallet();
        Wallet second = wallet();
        second.getKeystores().clear();
        second.getKeystores().add(Keystore.fromSeed(new DeterministicSeed("legal winner thank year wave sausage worth useful legal winner thank yellow", "", 0, DeterministicSeed.Type.BIP39),
                ScriptType.P2WPKH.getDefaultDerivation()));
        second.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE, ScriptType.P2WPKH, second.getKeystores(), 1));
        Screen s = load(List.of(first, second), withPicture((path, headers, body) -> listed(first, true), new ArrayList<>()), null);
        onScreen(s);
        onFx(() -> assertSame(first, ((ComboBox<?>)s.get("walletCombo")).getValue()));
        onFx(() -> PayNymController.choose(second));
        onFx(() -> assertSame(second, ((ComboBox<?>)s.get("walletCombo")).getValue()));
    }

    @Test
    void thePaymentCodeBoxGrowsToShowTheWholeCode() throws Exception {
        Wallet wallet = wallet();
        Screen s = load(List.of(wallet), (path, headers, body) -> listed(wallet, true), null);
        shown.add(s);
        AtomicReference<javafx.scene.Scene> scene = new AtomicReference<>();
        onFx(() -> {
            scene.set(new javafx.scene.Scene(new javafx.scene.control.ScrollPane(s.root()), 1100, 640));
            ((javafx.scene.control.ScrollPane)scene.get().getRoot()).setFitToWidth(true);
            scene.get().getRoot().applyCss();
            scene.get().getRoot().layout();
        });
        onFx(() -> assertEquals(2, s.code().getPrefRowCount(), "the code fits in two lines at the usual width"));

        onFx(() -> {
            ((javafx.scene.control.ScrollPane)scene.get().getRoot()).setPrefViewportWidth(700);
            javafx.stage.Stage stage = new javafx.stage.Stage();
            stage.setScene(scene.get());
            stage.setWidth(700);
            stage.show();
            scene.get().getRoot().layout();
            scene.get().getRoot().layout();
        });
        onFx(() -> {
            assertTrue(s.code().getPrefRowCount() > 2, "a narrow window gives the code more lines, not a scrollbar");
            ((javafx.stage.Stage)scene.get().getWindow()).close();
        });
    }

    @Test
    void aScreenThatWasLeftStopsListening() throws Exception {
        Screen s = load(List.of(), (path, headers, body) -> fail("nothing is asked"), null);
        onScreen(s);
        onFx(() -> ((javafx.scene.Scene)s.root().getScene()).setRoot(new javafx.scene.layout.Pane()));
        walletsChanged(List.of(wallet()));
        onFx(() -> assertEquals("No wallet to show", s.title().getText(), "a screen no longer shown is left alone"));
    }

    @Test
    void withoutTorNothingIsAskedAndItSaysSo() throws Exception {
        Wallet wallet = wallet();
        Screen s = load(List.of(wallet), (path, headers, body) -> fail("nothing is asked without Tor"), "Tor is not running, and Ashigaru does not connect to this service directly");
        onFx(() -> {
            assertEquals(wallet.getPaymentCode().toString(), s.code().getText());
            assertEquals("PayNyms need Tor", s.title().getText());
            assertTrue(s.detail().getText().contains("Tor is not running"), s.detail().getText());
            assertTrue(s.claim().isDisabled());
        });
    }

    @Test
    void aCodeWithNoPayNymIsCreatedThenClaimed() throws Exception {
        Wallet wallet = wallet();
        List<String> paths = new ArrayList<>();
        AtomicBoolean created = new AtomicBoolean();
        AtomicBoolean claimed = new AtomicBoolean();
        PayNymClaim.Directory directory = (path, headers, body) -> {
            paths.add(path);
            return switch(path) {
                case "/api/v1/nym" -> {
                    if(!created.get()) {
                        throw new PayNymService.DirectoryException(404, "nym not found");
                    }
                    yield listed(wallet, claimed.get());
                }
                case "/api/v1/create" -> {
                    created.set(true);
                    yield Map.of("claimed", claimed.get(), "token", "tok1");
                }
                case "/api/v1/claim" -> {
                    claimed.set(true);
                    yield Map.of("claimed", wallet.getPaymentCode().toString());
                }
                case "/api/v1/nym/add" -> Map.of("segwit", true);
                default -> throw new IOException("unexpected " + path);
            };
        };
        List<String> pictures = new ArrayList<>();
        Screen s = load(List.of(wallet), withPicture(directory, pictures), null);
        onFx(() -> {
            assertEquals("No PayNym yet", s.title().getText());
            assertEquals("Create PayNym", s.claim().getText());
            assertFalse(s.claim().isDisabled());
            assertFalse(pictureShown(s), "a code the directory does not have has no picture");
        });
        assertTrue(pictures.isEmpty(), "no picture is asked for a code the directory does not list");
        assertEquals(List.of("/api/v1/nym"), paths);

        //Create: the name and picture exist from here on, before any claim
        onFx(() -> s.claim().fire());
        onFx(() -> {
            assertEquals("+frosty-river-42", s.title().getText());
            assertEquals("Claim PayNym", s.claim().getText());
            assertTrue(s.claim().isVisible());
            assertTrue(s.copyHandle().isVisible());
            assertTrue(pictureShown(s), "a created PayNym shows its picture before it is claimed");
        });
        assertEquals(List.of("/api/v1/nym", "/api/v1/create", "/api/v1/nym"), paths);
        assertFalse(claimed.get(), "creating does not claim");

        //Claim
        onFx(() -> s.claim().fire());
        onFx(() -> {
            assertEquals("+frosty-river-42", s.title().getText());
            assertFalse(s.claim().isVisible(), "nothing left to claim");
            assertTrue(s.copyHandle().isVisible());
            assertTrue(pictureShown(s), "the claimed PayNym's picture is shown");
        });
        assertEquals(List.of("/api/v1/nym", "/api/v1/create", "/api/v1/nym",
                "/api/v1/create", "/api/v1/claim", "/api/v1/nym/add", "/api/v1/nym"), paths);
        assertTrue(pictures.stream().allMatch(wallet.getPaymentCode().toString()::equals));
    }

    @Test
    void aCreatedButUnclaimedPayNymOffersTheClaim() throws Exception {
        Wallet wallet = wallet();
        Screen s = load(List.of(wallet), withPicture((path, headers, body) -> listed(wallet, false), new ArrayList<>()), null);
        onFx(() -> {
            assertEquals("+frosty-river-42", s.title().getText());
            assertEquals("Claim PayNym", s.claim().getText());
            assertTrue(s.claim().isVisible());
            assertTrue(pictureShown(s));
        });
    }

    @Test
    void aPayNymClaimedElsewhereIsShownAndNotClaimedAgain() throws Exception {
        Wallet wallet = wallet();
        Screen s = load(List.of(wallet), withPicture((path, headers, body) -> {
            assertEquals("/api/v1/nym", path);
            return listed(wallet, true);
        }, new ArrayList<>()), null);
        onFx(() -> {
            assertEquals("+frosty-river-42", s.title().getText());
            assertFalse(s.claim().isVisible());
            assertTrue(s.copyHandle().isVisible());
            assertTrue(pictureShown(s));
        });
    }

    @Test
    void aPictureThatCannotBeFetchedLeavesNoGap() throws Exception {
        Wallet wallet = wallet();
        Screen s = load(List.of(wallet), new PayNymClaim.Directory() {
            @Override
            public Map<String, Object> post(String path, Map<String, String> headers, Map<String, Object> body) {
                return listed(wallet, true);
            }

            @Override
            public byte[] avatar(String code) throws IOException {
                throw new IOException("connection reset");
            }
        }, null);
        onFx(() -> {
            assertEquals("+frosty-river-42", s.title().getText(), "the PayNym is shown without its picture");
            assertFalse(((javafx.scene.Node)s.get("avatarBox")).isManaged(), "no gap where the picture would go");
        });
    }

    @Test
    void aDirectoryFailureIsReportedWithAWayToTryAgain() throws Exception {
        Wallet wallet = wallet();
        Screen s = load(List.of(wallet), (path, headers, body) -> {
            throw new IOException("connection reset");
        }, null);
        onFx(() -> {
            assertEquals("Could not check the PayNym directory", s.title().getText());
            assertTrue(s.detail().getText().contains("connection reset"));
            assertTrue(((Button)s.get("refreshBtn")).isVisible());
        });
    }
}

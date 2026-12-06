package dev.regnum.economy.client;

import dev.regnum.economy.money.*;
import dev.regnum.economy.trade.*;
import dev.regnum.economy.market.MarketPackets;
import dev.regnum.economy.market.NpcCharterPackets;
import dev.regnum.economy.market.TreasuryPackets;
import dev.regnum.economy.npc.NpcEditor;
import dev.regnum.economy.npc.NpcPackets;
import dev.sakhno.regnum.ui.client.RegnumUi;
import dev.sakhno.regnum.ui.client.RoyalConfirmationScreen;
import dev.regnum.economy.npc.NpcPackets.ShopAction;
import dev.regnum.economy.npc.NpcPackets.ShopView;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import dev.sakhno.regnum.nations.api.v1.*;
import dev.sakhno.regnum.ui.client.UiFormats;
import dev.sakhno.regnum.nations.api.client.v1.EconomyContext;
import dev.sakhno.regnum.nations.client.ui.EconomyScreen;
import dev.sakhno.regnum.nations.client.ui.KingdomManagementScreen;
import dev.sakhno.regnum.nations.networking.EconomyNavigationPayloads;
import dev.sakhno.regnum.nations.networking.KingdomManagementPayloads;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.lwjgl.glfw.GLFW;

/** Synthetic native-client checks. No world, financial packet or server mutation is needed. */
public final class EconomyUiChecks implements ClientModInitializer {
    private static final UUID ID=new UUID(0,1);
    private static final List<String> CAPTURES = List.of("trade-uk-compact", "shop-uk-compact", "buyer-uk-compact",
            "sale-review-uk", "shop-uk-normal", "trade-uk-normal", "trade-en-compact", "shop-en-compact",
            "purchase-review-en", "shop-en-normal", "trade-en-normal", "trade-uk-max", "trade-en-timeout",
            "trade-en-pending", "trade-uk-inventory-warning", "trade-en-tooltip",
            "trade-en-mid", "trade-uk-mid", "trade-en-wide", "trade-uk-wide", "nations-kingdom-en", "nations-economy-en",
            "shop-en-mid", "welcome-uk-normal",
            "market-en-normal", "market-uk-mid", "market-post-en-normal", "market-post-uk-mid",
            "talk-en-compact", "talk-uk-compact", "talk-en-mid", "talk-uk-normal", "talk-long-en-compact",
            "talk-long-uk-mid", "talk-long-en-normal", "bank-en-normal", "bank-uk-compact", "bank-long-uk-mid",
            "city-uk-normal", "city-en-compact", "city-long-en-mid",
            "editor-overview-en-normal", "editor-overview-uk-compact", "editor-identity-unsaved-en-mid",
            "editor-identity-uk-normal", "editor-dialogue-en-normal", "editor-dialogue-long-uk-compact",
            "editor-catalogue-en-normal", "editor-catalogue-long-uk-mid", "editor-catalogue-buyer-en-compact",
            "editor-escrow-en-mid", "editor-escrow-uk-normal", "editor-escrow-long-en-compact");
    private int stage, layouts, captureTicks;
    private CompletableFuture<Void> reload;
    private final long started=System.nanoTime();
    @Override public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            try {
                GLFW.glfwHideWindow(mc.getWindow().getWindow());
                if (System.nanoTime()-started>180_000_000_000L) throw new AssertionError("UI checks timed out");
                if (mc.getOverlay()!=null) return;
                if (mc.screen instanceof AccessibilityOnboardingScreen) mc.setScreen(new TitleScreen());
                if (stage>=2) {
                    if (captureTicks == 0 && !prepareCapture(mc)) return;
                    if (++captureTicks<10) return;
                    Files.createDirectories(Path.of("checks/captures"));
                    String capture = CAPTURES.get(stage - 2);
                    try (var pixels=net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                        int[] viewport = captureViewport(capture);
                        require(pixels.getWidth() == viewport[0] && pixels.getHeight() == viewport[1],
                                "Capture framebuffer: " + capture + " " + Arrays.toString(viewport));
                        pixels.writeToFile(Path.of("checks/captures", capture + ".png"));
                    }
                    if (stage - 1 == CAPTURES.size()) mc.stop();
                    else { stage++; captureTicks=0; }
                    return;
                }
                if (!(mc.screen instanceof TitleScreen)) return;
                if (stage==0) {
                    if (!mc.getLanguageManager().getSelected().equals("en_us")) {
                        mc.getLanguageManager().setSelected("en_us"); mc.reloadResourcePacks(); return;
                    }
                    checkLocale(mc); mc.getLanguageManager().setSelected("uk_ua"); reload=mc.reloadResourcePacks(); stage=1;
                } else if (stage==1&&reload.isDone()) {
                    reload.join(); checkLocale(mc); checkMarketLinks();
                    Files.createDirectories(Path.of("checks"));
                    Files.writeString(Path.of("checks/passed.txt"),"PASS "+layouts+" native layouts in EN/UK; buyer and shop views, safe focus, trade slots and states, stale reviews, market suggestions\n");
                    System.out.println("ECONOMY UI PASS: "+layouts+" layouts"); stage=2;
                }
            } catch (Throwable e) { e.printStackTrace(); System.exit(1); }
        });
    }
    private void checkLocale(Minecraft mc) throws Exception {
        for (var denomination : Denomination.values()) {
            var model = mc.getItemRenderer().getModel(new ItemStack(denomination.item()), null, null, 0);
            require(model != mc.getModelManager().getMissingModel(), "Every coin resolves to a baked Minecraft item model");
        }
        for (int[] size:List.of(new int[]{320,240},new int[]{640,360},new int[]{1100,760})) {
            checkNpc(mc,size);
            checkMarket(mc,size);
            Inventory inventory=new Inventory(null);
            var constructor=WalletMenu.class.getDeclaredConstructor(int.class,Inventory.class); constructor.setAccessible(true);
            var walletMenu=constructor.newInstance(1,inventory);
            walletMenu.setState(new WalletPackets.State(1,ID,4,0,Long.MAX_VALUE,-1));
            var wallet=new WalletScreen(walletMenu,inventory,Component.translatable("container.regnum-economy.wallet"));
            check(mc,wallet,size);
            require(!((EditBox)get(wallet,"amount")).visible,"Deposit mode hides withdrawal input");
            ((Button)get(wallet,"withdrawMode")).onPress();
            check(mc,wallet,size);
            require(!((Button)get(wallet,"deposit")).visible,"Withdraw mode hides deposit controls");
            var amount=(EditBox)get(wallet,"amount"); amount.setValue("15"); wallet.setFocused(amount);
            wallet.keyPressed(GLFW.GLFW_KEY_ENTER,0,0);
            require((long)get(wallet,"pending")==0,"Enter in the amount field sends no withdrawal");
            require(wallet.getFocused()==get(wallet,"withdraw"),"Enter moves to explicit withdrawal control");
            var before=walletMenu.state(); set(wallet,"latestRequest",9L);
            wallet.accept(new WalletPackets.State(1,ID,99,8,0,0)); require(walletMenu.state()==before,"Outdated wallet reply ignored");
            checkTrade(mc, size);
            var entity=new EntitySnapshot(EntityRef.city(ID),"Long City ".repeat(5),ID,ID,Optional.empty(),Optional.empty(),0xffaaaaaa,Optional.empty(),ResourceLocation.withDefaultNamespace("overworld"),BlockPos.ZERO);
            for (boolean permitted:List.of(false,true)) {
                var treasury=new TreasuryScreen(new EconomyContext(entity,"owner",Set.of()),new TitleScreen());
                UUID screen=(UUID)get(treasury,"screen");
                treasury.accept(new TreasuryPackets.State(screen,0,ID,4,Long.MAX_VALUE,Long.MAX_VALUE,permitted,permitted,"ready"));
                check(mc,treasury,size); ((EditBox)get(treasury,"amount")).setValue("100");
                var review=TreasuryScreen.class.getDeclaredMethod("review",int.class); review.setAccessible(true); review.invoke(treasury,TreasuryPackets.DEPOSIT);
                require((int)get(treasury,"review")== (permitted?TreasuryPackets.DEPOSIT:-1),"Review requires current permission");
                if (permitted) {
                    check(mc,treasury,size);
                    require(((AbstractWidget)treasury.getFocused()).getMessage().getString().equals(Component.translatable("screen.regnum-economy.treasury.cancel").getString()),"Review focuses Cancel");
                    treasury.accept(new TreasuryPackets.State(screen,0,ID,5,-1,-1,false,false,"stale_context"));
                    require((int)get(treasury,"review")==-1,"Political invalidation cancels review");
                    require((long)get(treasury,"pending")==0,"Review never sends a transfer");
                }
            }
            checkCharters(mc, size, entity);
        }
    }
    private void checkNpc(Minecraft mc, int[] size) throws Exception {
        for (String role : List.of("merchant", "buyer", "banker", "official", "guard", "generic")) {
            for (boolean longText : List.of(false, true)) {
                var page = conversationPage(role, longText);
                var screen = new NpcScreen(page);
                check(mc, screen, size);
                require(!page.role().getString().startsWith("npc.regnum-economy."), "Every role is localized");
                var replies = screen.children().stream().filter(ReplyRow.class::isInstance).map(ReplyRow.class::cast).toList();
                require(replies.size() == page.choices().size() - (page.back() >= 0 ? 1 : 0),
                        "Every choice except Back is a numbered reply; Back is a banner control");
                for (int i = 1; i < replies.size(); i++) {
                    require(replies.get(i).getY() > replies.get(i - 1).getY() && replies.get(i).getX() == replies.getFirst().getX(),
                            "Replies read top to bottom in one column");
                }
                require(screen.getNarrationMessage().getString().contains(page.speaker().affiliation().getString())
                        && page.info().stream().allMatch(row -> screen.getNarrationMessage().getString().contains(row.label().getString())),
                        "Narration includes affiliation and every information row");
                var sent = new ArrayList<Integer>();
                set(screen, "testSelect", (java.util.function.IntConsumer) sent::add);
                require(!screen.keyPressed(GLFW.GLFW_KEY_1 + replies.size(), 0, 0) || replies.size() >= 8,
                        "A number key without a reply does nothing");
                if (replies.isEmpty()) {
                    require(screen.getFocused() instanceof AbstractWidget back && back.getMessage().equals(npcText("back")),
                            "A page with only Back focuses the banner Back control");
                    ((AbstractButton) screen.getFocused()).onPress();
                    require(sent.equals(List.of(page.back())), "The banner Back sends the server's back choice");
                    continue;
                }
                screen.keyPressed(GLFW.GLFW_KEY_1 + replies.size() - 1, 0, 0);
                require(sent.equals(List.of(page.choices().indexOf(replies.getLast().getMessage()) >= 0
                                ? replyChoice(page, replies.size() - 1) : -2)) && replies.stream().noneMatch(row -> row.active),
                        "A number key chooses its reply once and locks the page until the server answers");
                screen.keyPressed(GLFW.GLFW_KEY_1, 0, 0);
                require(sent.size() == 1, "Further keys send nothing while a reply is pending");
            }
        }
        for (var view : ShopView.values()) {
            for (boolean available : List.of(true, false)) {
                var shop = new NpcScreen(shopPage(view, available, false, true));
                check(mc, shop, size);
                if (view == ShopView.PURCHASE || view == ShopView.SALE) {
                    require(((AbstractWidget)shop.getFocused()).getMessage().equals(npcText("cancel")),
                            "Purchase and sale reviews initially focus Cancel");
                    String total = UiFormats.number(view == ShopView.PURCHASE ? 1260 : 288).getString();
                    require(shop.getNarrationMessage().getString().contains(total),
                            "Narration includes the review total for all lots");
                    var buttons = shop.children().stream().filter(Button.class::isInstance).map(Button.class::cast).toList();
                    require(buttons.stream().anyMatch(b -> b.getMessage().getString().equals("+") && b.active)
                            && buttons.stream().anyMatch(b -> b.getMessage().getString().equals("−") && b.active),
                            "The review offers a server-issued lot stepper");
                    shop.resize(mc, size[0], size[1]);
                    require(((AbstractWidget)shop.getFocused()).getMessage().equals(npcText("cancel")),
                            "Resize retains safe review focus");
                } else {
                    var buttons = shop.children().stream().filter(Button.class::isInstance).map(Button.class::cast).toList();
                    require(buttons.stream().anyMatch(b -> b.getMessage().equals(npcText("shop.buy_lot"))) == (view == ShopView.CATALOGUE),
                            "The buyer has no purchase control");
                    require(buttons.stream().anyMatch(b -> b.getMessage().equals(npcText("shop.sell_lot")) && b.active) == available,
                            "A sale is enabled only for a current sale action");
                    long rows = shop.children().stream().filter(ListingRow.class::isInstance).count();
                    require(rows == NpcPackets.SHOP_PAGE_SIZE, "Five compact listings fit on one page");
                    require(buttons.stream().anyMatch(b -> b.getMessage().equals(npcText(view == ShopView.BUYER ? "shop.sell_again" : "shop.buy_again"))) == available,
                            "A repeat action is shown only when the server issued it");
                }
            }
        }
        check(mc, new NpcScreen(shopPage(ShopView.BUYER, false, true, false)), size);
        require(!npcText("bank.open").getString().startsWith("npc.regnum-economy."), "NPC strings are localized");
        checkEditor(mc, size);
        var welcome = new NpcScreen(welcomePage());
        check(mc, welcome, size);
        require(((AbstractWidget) welcome.getFocused()).getMessage().equals(npcText("browse")),
                "The dialogue starts on its main next step");
    }

    /** The page choice behind the n-th numbered reply: choices in order, skipping Back. */
    private static int replyChoice(NpcPackets.Page page, int reply) {
        for (int i = 0, n = 0; i < page.choices().size(); i++) {
            if (i == page.back()) continue;
            if (n++ == reply) return i;
        }
        return -1;
    }

    /** The longest names and dialogue the server accepts (RegnumNpc.NAME_LIMIT and DIALOGUE_LIMIT). */
    private static final String LONG_NAME = "Wilhelmina Featherstonehaugh-Montgomery of Quays";
    private static final String LONG_DIALOGUE = ("The river carries grain, timber and rumours alike; every barge that ties up "
            + "here pays its toll in one or the other, and I keep the ledger of both. ").repeat(2).substring(0, 240);

    private static NpcPackets.Page conversationPage(String role, boolean longText) {
        boolean bank = role.equals("banker"), city = role.equals("official");
        Component body = longText ? Component.literal(LONG_DIALOGUE)
                : npcText(bank ? "bank.intro" : city ? "city.intro" : "greeting");
        List<NpcPackets.InfoRow> info = bank ? List.of(
                NpcPackets.InfoRow.coins(npcText("bank.label.wallet"), longText ? 9_876_543_210L : 12_345),
                NpcPackets.InfoRow.text(npcText("bank.label.rates"), npcText("bank.rates")))
                : city ? List.of(
                NpcPackets.InfoRow.text(npcText("city.label.city"), Component.literal(longText ? "Long City ".repeat(5) : "Alderhaven")),
                NpcPackets.InfoRow.text(npcText("city.label.owner"), Component.literal("Steve")),
                NpcPackets.InfoRow.text(npcText("city.label.kingdom"), Component.literal("Westmarch"))) : List.of();
        List<Component> choices = bank ? List.of(npcText("bank.open"), npcText("back"))
                : city ? List.of(npcText("back"))
                : longText ? List.of(npcText("browse"), npcText("more"), npcText("bank.open"), npcText("city"), npcText("edit"),
                        Component.literal("A reply long enough to be cut short in a compact window"), npcText("more"), npcText("browse"))
                : List.of(npcText("browse"), npcText("more"), npcText("edit"));
        int back = choices.indexOf(npcText("back"));
        var affiliation = longText ? npcText("affiliation.city_kingdom", "Long City ".repeat(5), "Westmarch")
                : npcText("affiliation.city_kingdom", "Alderhaven", "Westmarch");
        return new NpcPackets.Page(ID, Component.literal(longText ? LONG_NAME : "Hilda"), npcText("role." + role), body,
                ItemStack.EMPTY, choices, null, back == 0 ? -1 : 0, new NpcPackets.Speaker(-1, bank ? "banker" : city ? "official" : "merchant", affiliation), info, back);
    }

    private static NpcEditor.State editorState(String role, boolean longText) {
        boolean buyer = role.equals("buyer"), trader = buyer || role.equals("merchant");
        List<NpcEditor.Offer> offers = new ArrayList<>();
        if (trader) {
            var items = List.of(Items.BREAD, Items.APPLE, Items.WHEAT, Items.CARROT, Items.ENCHANTED_GOLDEN_APPLE, Items.COOKED_BEEF,
                    Items.OAK_LOG, Items.EMERALD, Items.IRON_INGOT);
            for (int i = 0; i < (longText ? items.size() : 4); i++) {
                var stack = new ItemStack(items.get(i));
                if (longText && i == 4) stack.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                        Component.literal("Apple of the Long Afternoon Harvest Festival"));
                offers.add(new NpcEditor.Offer(new UUID(1, i), stack, 12, buyer ? 0 : (i == 4 ? 1_234_567 : 420), 96, i * 5, 3));
            }
        }
        var presets = role.equals("merchant") ? List.of(
                new NpcEditor.PresetChoice("regnum-economy:baker", npcText("preset.baker.title"), 4),
                new NpcEditor.PresetChoice("regnum-economy:blacksmith", npcText("preset.blacksmith.title"), 5))
                : List.<NpcEditor.PresetChoice>of();
        int flags = (trader ? NpcEditor.Snapshot.CATALOGUE | NpcEditor.Snapshot.STOCK | NpcEditor.Snapshot.AVAILABLE | NpcEditor.Snapshot.RETURN : 0)
                | (buyer ? NpcEditor.Snapshot.BUYER : 0) | NpcEditor.Snapshot.CITY
                | NpcEditor.Snapshot.REMOVE | NpcEditor.Snapshot.EMPTY_ESCROW;
        var snapshot = new NpcEditor.Snapshot(-1, "8f0c3c51-6a73-4c47-9b2a-0f1d3c2b4a5e", longText ? LONG_NAME : "Hilda", "",
                longText ? LONG_DIALOGUE : "",
                "", role.equals("merchant") ? "merchant" : "banker", role.equals("merchant") ? "regnum-economy:baker" : "",
                role.equals("merchant") ? npcText("preset.baker.title") : Component.empty(), npcText("role." + role),
                role.equals("merchant") ? npcText("preset.baker.title") : npcText("role." + role),
                role.equals("merchant") ? npcText("preset.baker.greeting") : npcText("greeting"), npcText("details.default"),
                npcText("affiliation.city_kingdom", longText ? "Long City ".repeat(5) : "Alderhaven", "Westmarch"), true, flags,
                12_345, 6_789, offers, presets, new ItemStack(Items.EMERALD));
        return new NpcEditor.State(ID, 0, 77, Component.empty(), true, snapshot);
    }

    private void checkEditor(Minecraft mc, int[] size) throws Exception {
        for (String role : List.of("merchant", "buyer", "generic")) {
            for (boolean longText : List.of(false, true)) {
                var editor = new NpcEditorScreen(editorState(role, longText));
                int tabs = role.equals("generic") ? 3 : 5;
                for (int tab = 0; tab < tabs; tab++) {
                    set(editor, "tab", tab);
                    check(mc, editor, size);
                }
                require(editor.children().stream().filter(RegnumUi.RoyalButton.class::isInstance).count() >= tabs,
                        "Only roles with a catalogue get the Catalogue and Escrow tabs");
                if (role.equals("buyer")) {
                    set(editor, "tab", NpcEditorScreen.CATALOGUE);
                    check(mc, editor, size);
                    @SuppressWarnings("unchecked") var keyed = (Map<String, AbstractWidget>) get(editor, "keyed");
                    require(!keyed.containsKey("ask") && keyed.containsKey("bid"), "A buyer has no sale price field");
                }
            }
        }
        // Overview footer controls (Face me + Remove confirmation).
        var overviewSent = new ArrayList<NpcEditor.Request>();
        var overviewEditor = new NpcEditorScreen(editorState("merchant", false));
        set(overviewEditor, "testSend", (java.util.function.Consumer<NpcEditor.Request>) overviewSent::add);
        check(mc, overviewEditor, size);
        @SuppressWarnings("unchecked") var overviewKeyed = (Map<String, AbstractWidget>) get(overviewEditor, "keyed");
        require(overviewKeyed.get("face").active && overviewKeyed.get("remove-npc").active,
                "Overview exposes Face me and Remove when permitted with empty escrow");
        var prevOverview = mc.screen;
        ((AbstractButton) overviewKeyed.get("remove-npc")).onPress();
        require(mc.screen instanceof RoyalConfirmationScreen && overviewSent.isEmpty(),
                "Remove NPC asks for confirmation before sending");
        check(mc, mc.screen, size);
        mc.setScreen(prevOverview);
        ((AbstractButton) overviewKeyed.get("face")).onPress();
        require(overviewSent.size() == 1 && overviewSent.getFirst().action() == NpcEditor.FACE,
                "Face me sends a FACE request");

        // Drafts, focus and the single Save request.
        var sent = new ArrayList<NpcEditor.Request>();
        var editor = new NpcEditorScreen(editorState("merchant", false));
        set(editor, "testSend", (java.util.function.Consumer<NpcEditor.Request>) sent::add);
        set(editor, "tab", NpcEditorScreen.IDENTITY);
        check(mc, editor, size);
        @SuppressWarnings("unchecked") var keyed = (Map<String, AbstractWidget>) get(editor, "keyed");
        require(!keyed.get("save").active, "Save is disabled until something changed");
        var name = (EditBox) keyed.get("name");
        name.setValue("Hilda the Baker");
        require(keyed.get("save").active && keyed.get("revert").active && !keyed.get("apply").active,
                "Typing enables Save and Revert and blocks Apply immediately");
        editor.setFocused(name);
        editor.resize(mc, size[0], size[1]);
        @SuppressWarnings("unchecked") var resized = (Map<String, AbstractWidget>) get(editor, "keyed");
        require(((EditBox) resized.get("name")).getValue().equals("Hilda the Baker") && editor.getFocused() == resized.get("name"),
                "Resizing keeps unsaved drafts and focus");
        require(resized.get("save").active && !resized.get("apply").active, "Save is enabled; applying a preset waits for it");
        ((AbstractButton) resized.get("save")).onPress();
        require(sent.size() == 1 && sent.getFirst().action() == NpcEditor.SAVE && sent.getFirst().name().equals("Hilda the Baker")
                        && sent.getFirst().revision() == 77 && sent.getFirst().request() == 1,
                "Save sends all cosmetic fields once, with the revision on screen");
        @SuppressWarnings("unchecked") var locked = (Map<String, AbstractWidget>) get(editor, "keyed");
        require(!locked.get("save").active && !locked.get("revert").active && !locked.get("appearance+").active,
                "The editor locks while the server answers");
        ((AbstractButton) locked.get("save")).onPress();
        require(sent.size() == 1, "A pending request is never sent twice");
        // A stale answer refreshes values but keeps the unsaved draft.
        var other = editorState("merchant", false);
        var changed = new NpcEditor.Snapshot(other.snapshot().entity(), other.snapshot().uuid(), "Hilda", "Head baker", "", "",
                "merchant", other.snapshot().preset(), other.snapshot().presetName(), other.snapshot().role(),
                other.snapshot().defaultRoleTitle(), other.snapshot().defaultGreeting(), other.snapshot().defaultDetails(),
                other.snapshot().affiliation(), true, other.snapshot().flags(), 12_345, 6_789, other.snapshot().offers(),
                other.snapshot().presets(), ItemStack.EMPTY);
        editor.accept(new NpcEditor.State(ID, 1, 78, npcText("editor.stale"), false, changed));
        require(get(editor, "name").equals("Hilda the Baker") && get(editor, "roleTitle").equals("Head baker") == false,
                "A stale reply keeps the unsaved draft instead of overwriting it");
        editor.accept(new NpcEditor.State(ID, 0, 76, Component.empty(), true, other.snapshot()));
        require((long) get(editor, "latest") == 1, "An older reply is ignored");
        // Inverted spread asks for confirmation before saving.
        set(editor, "tab", NpcEditorScreen.CATALOGUE);
        check(mc, editor, size);
        @SuppressWarnings("unchecked") var catKeyed = (Map<String, AbstractWidget>) get(editor, "keyed");
        ((EditBox) catKeyed.get("ask")).setValue("10");
        ((EditBox) catKeyed.get("bid")).setValue("20");
        var prevCat = mc.screen;
        ((AbstractButton) catKeyed.get("save-terms")).onPress();
        require(mc.screen instanceof RoyalConfirmationScreen && sent.size() == 1,
                "Inverted spread asks for confirmation before sending");
        check(mc, mc.screen, size);
        mc.setScreen(prevCat);
        // Money moves only after confirmation; Max fills available bounds.
        set(editor, "tab", NpcEditorScreen.ESCROW);
        set(editor, "name", "Hilda");
        set(editor, "roleTitle", "Head baker");
        check(mc, editor, size);
        @SuppressWarnings("unchecked") var escrow = (Map<String, AbstractWidget>) get(editor, "keyed");
        ((AbstractButton) escrow.get("funds-max")).onPress();
        require(((EditBox) escrow.get("funds-amount")).getValue().equals("6789"),
                "Funds Max fills the available wallet/treasury cap");
        ((AbstractButton) escrow.get("stock-max")).onPress();
        require(((EditBox) escrow.get("stock-amount")).getValue().equals("3"),
                "Stock Max fills the carried stack cap");
        ((EditBox) escrow.get("funds-amount")).setValue("99999999");
        require(!escrow.get("funds-deposit").active, "A deposit larger than the wallet is disabled");
        ((EditBox) escrow.get("funds-amount")).setValue("100");
        require(escrow.get("funds-deposit").active && escrow.get("funds-collect").active, "A valid amount enables both directions");
        var previous = mc.screen;
        ((AbstractButton) escrow.get("funds-deposit")).onPress();
        require(mc.screen instanceof RoyalConfirmationScreen && sent.size() == 1, "A deposit asks for confirmation before sending");
        check(mc, mc.screen, size);
        mc.setScreen(previous);
        // Closing with unsaved drafts asks first; the drafts survive Cancel.
        set(editor, "tab", NpcEditorScreen.IDENTITY);
        set(editor, "name", "Unsaved name");
        check(mc, editor, size);
        editor.onClose();
        require(mc.screen instanceof RoyalConfirmationScreen, "Closing with unsaved changes asks before discarding them");
        check(mc, mc.screen, size);
        mc.setScreen(previous);
        require(get(editor, "name").equals("Unsaved name"), "Cancelling keeps the drafts");
        // An expired session disables everything except Close.
        editor.accept(new NpcEditor.State(new UUID(0, 0), 2, -1, npcText("editor.expired"), false, null));
        check(mc, editor, size);
        require(editor.children().stream().filter(AbstractWidget.class::isInstance).map(AbstractWidget.class::cast)
                        .filter(widget -> widget.active).count() == 1, "A closed editor leaves only Close active");
    }

    private void checkCharters(Minecraft mc, int[] size, EntitySnapshot entity) throws Exception {
        var sent = new ArrayList<NpcCharterPackets.Request>();
        var screen = new CharterScreen(new EconomyContext(entity, "owner", Set.of()), new TitleScreen());
        set(screen, "testSend", (java.util.function.Consumer<NpcCharterPackets.Request>) sent::add);
        UUID sid = screen.screenId();
        var catalog = List.of(
                new NpcCharterPackets.CatalogOption("regnum-economy:baker", npcText("preset.baker.title"),
                        npcText("role.merchant"), "merchant", 2_500, 2, 1),
                new NpcCharterPackets.CatalogOption("regnum-economy:banker", npcText("preset.banker.title"),
                        npcText("role.banker"), "banker", 10_000, 1, 0));
        var charters = List.of(
                new NpcCharterPackets.OwnedCharter(new UUID(2, 1), "regnum-economy:baker",
                        npcText("preset.baker.title"), false, false),
                new NpcCharterPackets.OwnedCharter(new UUID(2, 2), "regnum-economy:blacksmith",
                        npcText("preset.blacksmith.title"), true, true));
        check(mc, screen, size);
        screen.accept(new NpcCharterPackets.State(sid, sent.size(), ID, 1, 15_000, 8,
                true, true, true, catalog, charters, "ready"));
        check(mc, screen, size);
        @SuppressWarnings("unchecked") var buyKeyed = (Map<String, AbstractWidget>) get(screen, "keyed");
        require(buyKeyed.get("buy").active, "Buy charter is active when affordable and under limits");
        var previous = mc.screen;
        ((AbstractButton) buyKeyed.get("buy")).onPress();
        require(mc.screen instanceof RoyalConfirmationScreen, "Buying a charter asks for confirmation");
        check(mc, mc.screen, size);
        mc.setScreen(previous);

        set(screen, "tab", CharterScreen.OWNED);
        check(mc, screen, size);
        @SuppressWarnings("unchecked") var ownedKeyed = (Map<String, AbstractWidget>) get(screen, "keyed");
        require(ownedKeyed.get("place").active, "Unplaced charter offers Place here when standing in city");
        int beforePlace = sent.size();
        ((AbstractButton) ownedKeyed.get("place")).onPress();
        require(sent.size() == beforePlace + 1 && sent.getLast().action() == NpcCharterPackets.PLACE,
                "Place sends a PLACE request");
        screen.accept(new NpcCharterPackets.State(sid, sent.size(), ID, 2, -1, 0,
                false, false, false, List.of(), List.of(), "stale_context"));
        check(mc, screen, size);
    }

    private static NpcPackets.Page welcomePage() {
        return conversationPage("merchant", false);
    }

    private static MarketPackets.State marketState(boolean moderator, int filter, boolean active) {
        var renamed = new ItemStack(Items.STICK);
        renamed.set(DataComponents.CUSTOM_NAME, Component.literal("Diamond Sword"));
        var rows = List.of(new MarketPackets.Row(12, true, false, new ItemStack(Items.BREAD), 64, 420, 5),
                new MarketPackets.Row(13, false, false, new ItemStack(Items.IRON_INGOT), 2304, 1_234_567, 5),
                new MarketPackets.Row(14, true, true, renamed, 1, 99, 5),
                new MarketPackets.Row(15, true, false, new ItemStack(Items.ENCHANTED_GOLDEN_APPLE), 3, Long.MAX_VALUE, 0),
                new MarketPackets.Row(16, false, true, new ItemStack(Items.WHEAT), 32, 6, 5));
        return new MarketPackets.State(ID, 0, ID, 4, Component.translatable("message.regnum-economy.market.stale"),
                "Alderhaven Market", active, moderator, 12_345, 25, 5, 1, 3, filter, rows, 7, 150, 2, 8);
    }

    private static List<Button> buttons(Screen screen) {
        return screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast).toList();
    }

    private void checkMarket(Minecraft mc, int[] size) throws Exception {
        for (boolean moderator : List.of(false, true)) {
            var market = new MarketScreen(marketState(moderator, MarketPackets.FILTER_ALL, true));
            check(mc, market, size);
            require(market.getNarrationMessage().getString().contains("Alderhaven"), "Market narration names the market");
            for (int row = 0; row < 5; row++) {
                set(market, "selected", row);
                market.resize(mc, size[0], size[1]);
                check(mc, market, size);
                boolean own = row == 2 || row == 4;
                require(buttons(market).stream().anyMatch(b -> b.getMessage().equals(marketText("cancel_offer"))) == own,
                        "Only your own offer offers Cancel");
                require(buttons(market).stream().anyMatch(b -> b.getMessage().equals(marketText("remove"))) == (moderator && !own),
                        "Remove appears only for market officials, on other players' offers");
            }
            set(market, "selected", 0);
            set(market, "quantityValue", "1");
            market.resize(mc, size[0], size[1]);
            var quantity = (EditBox) get(market, "quantity");
            quantity.setValue("x");
            require(quantity.getValue().equals("1"), "Quantity accepts digits only");
            var buy = buttons(market).stream().filter(b -> b.getMessage().equals(marketText("buy"))).findFirst().orElseThrow();
            quantity.setValue("65");
            require(!buy.active, "More than the offered quantity cannot be requested");
            quantity.setValue("2");
            require(buy.active, "A valid quantity enables Buy without rebuilding the screen");
        }
        var inactive = new MarketScreen(marketState(false, MarketPackets.FILTER_MINE, false));
        check(mc, inactive, size);
        require(buttons(inactive).stream().filter(b -> b.getMessage().equals(marketText("buy"))).noneMatch(b -> b.active),
                "An inactive market cannot trade");
        var post = new MarketScreen(marketState(false, MarketPackets.FILTER_ALL, true));
        var inventory = new Inventory(null);
        inventory.setItem(9, new ItemStack(Items.EMERALD, 12));
        inventory.setItem(0, new ItemStack(Items.BREAD, 3));
        set(post, "testInventory", inventory);
        set(post, "posting", true);
        check(mc, post, size);
        require(post.children().stream().filter(b -> b.getClass().getSimpleName().equals("SlotButton")).count() == 36,
                "The picker shows the 36 inventory slots");
        set(post, "postSlot", 9);
        post.resize(mc, size[0], size[1]);
        var postButton = buttons(post).stream().filter(b -> b.getMessage().equals(marketText("post_sell"))).findFirst().orElseThrow();
        require(!postButton.active, "Posting needs a quantity and price");
        ((EditBox) get(post, "postQuantity")).setValue("13");
        ((EditBox) get(post, "postPrice")).setValue("5");
        require(!postButton.active, "A sell offer cannot exceed the picked stack");
        ((EditBox) get(post, "postQuantity")).setValue("12");
        require(postButton.active, "A valid sell offer can be posted");
        var closed = new MarketScreen(new MarketPackets.State(ID, 0, new UUID(0, 0), -1,
                Component.translatable("message.regnum-economy.market.nearby"), "", false, false, -1, 0, 0, 1, 1, 0,
                List.of(), 0, 0, 0, 0));
        check(mc, closed, size);
        require(closed.children().size() == 1, "A closed session only offers Close");
    }

    private static Component marketText(String key, Object... args) {
        return Component.translatable("screen.regnum-economy.market." + key, args);
    }

    private static Component npcText(String key, Object... args) {
        return Component.translatable("npc.regnum-economy." + key, args);
    }

    private static NpcPackets.Page shopPage(ShopView view, boolean available, boolean empty, boolean longName) {
        var item = empty ? ItemStack.EMPTY : new ItemStack(Items.BREAD);
        if (!empty && longName) item.set(DataComponents.CUSTOM_NAME, Component.literal("Long component-specific name ".repeat(3)));
        var actions = new LinkedHashMap<ShopAction, Component>();
        boolean review = view == ShopView.PURCHASE || view == ShopView.SALE;
        boolean buyer = view == ShopView.BUYER;
        var listings = review || empty ? List.<ItemStack>of() : List.of(item, new ItemStack(Items.APPLE), new ItemStack(Items.WHEAT),
                new ItemStack(Items.CARROT), new ItemStack(Items.ENCHANTED_GOLDEN_APPLE));
        if (review) {
            actions.put(ShopAction.CANCEL, npcText("cancel"));
            actions.put(ShopAction.LESS, Component.literal("−"));
            actions.put(ShopAction.MORE, Component.literal("+"));
            actions.put(ShopAction.CONFIRM, npcText(view == ShopView.PURCHASE ? "shop.confirm_buy" : "shop.confirm_sell"));
        } else if (!empty) {
            for (int i = 0; i < listings.size(); i++) actions.put(ShopAction.LISTINGS.get(i), listings.get(i).getHoverName());
            if (available && !buyer) actions.put(ShopAction.BUY, npcText("shop.buy_lot"));
            if (available) actions.put(ShopAction.SELL, npcText("shop.sell_lot"));
            if (available) actions.put(ShopAction.AGAIN, npcText(buyer ? "shop.sell_again" : "shop.buy_again"));
            actions.put(ShopAction.NEXT, npcText("shop.next"));
        }
        if (!review) actions.put(ShopAction.BACK, npcText("shop.dialogue"));
        var prices = listings.stream().map(listing -> buyer ? 96L : listing.is(Items.ENCHANTED_GOLDEN_APPLE) ? 1_234_567L : 420L).toList();
        var stocks = listings.isEmpty() ? List.<Integer>of() : List.of(24, 0, 12, 8, 2);
        var shop = new NpcPackets.Shop(view, 12_345, listings, 0, 1, empty || review ? 0 : 4, review ? 36 : 12, 24, 36,
                buyer ? 0 : review ? 1260 : 420, review ? 288 : 96, available ? Component.empty() : npcText("shop.no_space"),
                available ? Component.empty() : npcText("shop.stock_full"), List.copyOf(actions.keySet()), prices,
                review ? 3 : 1, review ? 8 : 1, stocks);
        Component body = empty ? npcText("shop.empty") : available && !review ? npcText("result.success") : Component.empty();
        return new NpcPackets.Page(ID, Component.literal("Miller"), npcText(buyer ? "role.buyer" : "role.merchant"),
                body, item, List.copyOf(actions.values()), shop);
    }

    private void checkTrade(Minecraft mc, int[] size) throws Exception {
        var inventory = new Inventory(null);
        Component title = Component.translatable("container.regnum-economy.trade", "Long partner name ".repeat(4));
        for (boolean own : List.of(false, true)) for (boolean other : List.of(false, true)) {
            var menu = tradeMenu(inventory);
            var trade = new TradeScreen(menu, inventory, title);
            boolean countdown = own && other;
            menu.setState(tradeState(7, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, own, other, countdown ? 3 : 0, 0));
            check(mc, trade, size);
            checkTradeSlots(trade, menu, countdown);
            var confirm = (Button)get(trade, "confirm");
            var cancel = (Button)get(trade, "cancel");
            var amount = (EditBox)get(trade, "amount");
            require(confirm.active && cancel.active && confirm.getMessage().equals(tradeText(own ? "pause" : "confirm")),
                    "Trading exposes Confirm or Pause, with Cancel available");
            require((boolean)get(trade, "amountEditable") == !own, "Confirmation locks the wallet input");
            String maximum = Long.toString(Long.MAX_VALUE);
            require(amount.getValue().equals(maximum) && mc.font.width(maximum) <= amount.getInnerWidth(),
                    "The maximum offer fits in the wallet field");
            // The header shows coin units; its tooltip and the partner field keep the exact copper amount.
            require(((Component)get(trade, "walletTooltip")).getString().contains(maximum)
                            && ((Component)get(trade, "partnerCoins")).getString().equals(maximum),
                    "Both readouts retain all digits");
            int detailWidth = (int)get(trade, "DETAILS_WIDTH");
            require(mc.font.width(tradeText("editing")) <= detailWidth && mc.font.width(tradeText("agreed")) + 9 <= detailWidth,
                    "Both localized offer states fit beside the 3x3 grids in " + mc.getLanguageManager().getSelected());
            for (String label : List.of("slots_editable", "slots_read_only", "slots_locked")) {
                require(mc.font.width(tradeText(label)) <= detailWidth, "Localized slot access fits: " + label);
            }
            int fieldWidth = (int)get(trade, "FIELD_WIDTH");
            for (String label : List.of("own_panel", "other_panel", "wallet_available", "virtual_coins")) {
                require(mc.font.width(tradeText(label)) <= fieldWidth, "Localized ledger label fits: " + label);
            }
            require(mc.font.width(maximum) <= fieldWidth - 8, "A full wallet value fits the ledger field");
            require(trade.getNarrationMessage().getString().contains(maximum), "Narration includes authoritative coin amounts");
            require(tradeStatus(trade, countdown ? "COUNTDOWN" : own ? "WAITING" : other ? "PARTNER_CONFIRMED" : "REVIEW"),
                    "Each confirmation combination has an explicit status");
            checkTradeHover(trade, "Long partner name");
            if (countdown) {
                menu.setState(tradeState(7, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, true, true, 1, 0));
                invoke(trade, "updateControls");
                require((int)get(trade, "countdownSeconds") == 1, "Countdown tracks the server even at the same revision");
                menu.setState(tradeState(7, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, true, true, 0, 0));
                invoke(trade, "updateControls");
                require(tradeStatus(trade, "BOTH_CONFIRMED"), "Both confirmations alone never announce completion");
            }
            set(trade, "submittedRevision", 7L);
            set(trade, "submittedAction", TradePackets.Action.CONFIRM);
            set(trade, "submittedAt", System.currentTimeMillis());
            invoke(trade, "updateControls");
            require(!confirm.active && cancel.active && tradeStatus(trade, own ? "PENDING_PAUSE" : "PENDING_CONFIRM"),
                    "A pending confirmation or pause waits for its acknowledgement");
            set(trade, "submittedAt", System.currentTimeMillis() - 20_000);
            invoke(trade, "updateControls");
            require(!confirm.active && tradeStatus(trade, "TIMEOUT") && (long)get(trade, "submittedRevision") == 7L,
                    "Timeout preserves the in-flight revision and keeps confirmation disabled");
        }

        var menu = tradeMenu(inventory);
        var trade = new TradeScreen(menu, inventory, title);
        check(mc, trade, size);
        require(tradeStatus(trade, "OPENING") && !((Button)get(trade, "confirm")).active
                && !((Button)get(trade, "cancel")).active, "Initial state has no enabled financial controls");
        menu.setState(tradeState(7, 0, 0, 100, false, false, 0, 0));
        invoke(trade, "updateControls");
        require(tradeStatus(trade, "EMPTY") && !((Button)get(trade, "confirm")).active, "Empty offers cannot confirm");
        var amount = (EditBox)get(trade, "amount");
        amount.setValue("150");
        invoke(trade, "updateControls");
        require(tradeStatus(trade, "INSUFFICIENT") && !((Button)get(trade, "confirm")).active, "Insufficient balance is explicit");
        set(trade, "submittedRevision", 7L);
        set(trade, "submittedAction", TradePackets.Action.OFFER_COINS);
        set(trade, "submittedAt", System.currentTimeMillis());
        invoke(trade, "updateControls");
        require(tradeStatus(trade, "PENDING_COINS") && (boolean)get(trade, "amountEditable"), "Pending amount edits can be coalesced");
        trade.setFocused(amount);
        amount.setFocused(true);
        amount.moveCursorTo(2, false);
        amount.setHighlightPos(1);
        trade.resize(mc, size[0], size[1]);
        require(trade.getFocused() == amount && amount.isFocused() && amount.getValue().equals("150")
                && amount.getCursorPosition() == 2 && amount.getHighlighted().equals("5"),
                "Resize keeps the active amount, caret, selection, and focus");
        trade.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
        require(!amount.isFocused() && (int)get(trade, "submittedAction") == TradePackets.Action.OFFER_COINS
                && (long)get(trade, "submittedRevision") == 7L, "Enter leaves the amount field without confirming");
        amount.setValue("10");
        for (int issue : List.of(TradePackets.State.INVENTORY_SPACE, TradePackets.State.COIN_BALANCE, TradePackets.State.SAVE_FAILED)) {
            menu.setState(tradeState(7 + issue, 10, 0, 100, false, false, 0, issue));
            invoke(trade, "updateControls");
            String expected = switch (issue) {
                case TradePackets.State.INVENTORY_SPACE -> "INVENTORY_SPACE";
                case TradePackets.State.COIN_BALANCE -> "BALANCE";
                default -> "SAVE_FAILED";
            };
            require(tradeStatus(trade, expected), "Server warning has a readable localized status: " + expected);
        }
        trade.setFocused(amount);
        amount.setFocused(true);
        trade.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0);
        require(trade.getFocused() == get(trade, "confirm"), "Tab moves from the wallet field to Confirm");
        trade.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0);
        require(trade.getFocused() == get(trade, "cancel"), "Tab moves from Confirm to Cancel");
        set(trade, "submittedRevision", menu.state().revision());
        set(trade, "submittedAction", TradePackets.Action.CANCEL);
        invoke(trade, "updateControls");
        require(tradeStatus(trade, "PENDING_CANCEL") && !((Button)get(trade, "cancel")).active,
                "Cancel stays visible without repeating the same pending request");
    }

    private boolean tradeStatus(TradeScreen screen, String name) throws Exception {
        var status = (Enum<?>)get(screen, "status");
        var lines = (List<?>)get(screen, "statusLines");
        String feedback = ((Component)get(screen, "feedback")).getString();
        return status.name().equals(name) && !feedback.contains("regnum-economy.trade.") && !lines.isEmpty() && lines.size() <= 2;
    }

    private void checkTradeHover(TradeScreen screen, String name) throws Exception {
        var hover = TradeScreen.class.getDeclaredMethod("hoverHelp", int.class, int.class);
        hover.setAccessible(true);
        require(((Component)hover.invoke(screen, 16, 12)).getString().contains(name), "A truncated title exposes the full partner name");
    }

    private void checkTradeSlots(TradeScreen screen, TradeMenu menu, boolean locked) throws Exception {
        var base = net.minecraft.client.gui.screens.inventory.AbstractContainerScreen.class;
        var hit = base.getDeclaredMethod("findSlot", double.class, double.class);
        hit.setAccessible(true);
        int left = containerOrigin(base, screen, "leftPos"), top = containerOrigin(base, screen, "topPos");
        require(left >= 0 && top >= 0 && left + containerOrigin(base, screen, "imageWidth") <= screen.width
                && top + containerOrigin(base, screen, "imageHeight") <= screen.height, "Folio binding fits the logical GUI");
        require(menu.slots.size() == 54, "Trade keeps nine slots per offer and all 36 inventory slots");
        for (int i = 0; i < menu.slots.size(); i++) {
            var slot = menu.slots.get(i);
            require(slot.index == i, "Trade menu protocol slot indices stay stable");
            if (i < 18) {
                int withinOffer = i % 9;
                int start = i < 9 ? TradeMenu.OWN_OFFER_X : TradeMenu.OTHER_OFFER_X;
                require(slot.x == start + withinOffer % 3 * 18 && slot.y == TradeMenu.OFFER_Y + withinOffer / 3 * 18
                        && slot.getContainerSlot() == withinOffer, "Both offer grids are 3x3 in their original order");
                require(slot.mayPlace(new ItemStack(Items.BREAD)) == (i < 9 && !locked) && slot.mayPickup(null) == (i < 9 && !locked),
                        "Partner slots stay read-only and the countdown locks the local offer");
            } else {
                int inventoryIndex = i - 18;
                int y = inventoryIndex < 27 ? inventoryIndex / 9 * 18 : 58;
                require(slot.x == TradeMenu.INVENTORY_X + inventoryIndex % 9 * 18 && slot.y == TradeMenu.INVENTORY_Y + y
                        && slot.getContainerSlot() == (inventoryIndex + 9) % 36, "Inventory and hotbar retain vanilla rows and indices");
            }
            int x = left + slot.x, y = top + slot.y;
            require(x >= 0 && y >= 0 && x + 16 <= screen.width && y + 16 <= screen.height, "Slot stays inside the viewport");
            require(hit.invoke(screen, x + 8.0, y + 8.0) == slot, "Rendered slot center matches its menu hitbox");
            for (var child : screen.children()) {
                if (child instanceof AbstractWidget widget)
                    require(x >= widget.getRight() || x + 16 <= widget.getX() || y >= widget.getBottom()
                                    || y + 16 <= widget.getY(), "Trade controls do not overlap slots");
            }
        }
    }

    private static int containerOrigin(Class<?> base, TradeScreen screen, String name) throws ReflectiveOperationException {
        var field = base.getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(screen);
    }

    private static TradeMenu tradeMenu(Inventory inventory) throws Exception {
        var constructor = TradeMenu.class.getDeclaredConstructor(int.class, Inventory.class);
        constructor.setAccessible(true);
        return constructor.newInstance(2, inventory);
    }

    private static TradePackets.State tradeState(long revision, long ownCoins, long otherCoins, long balance,
                                                  boolean own, boolean other, int seconds, int issue) {
        return new TradePackets.State(2, ID, revision, ownCoins, otherCoins, balance, own, other, seconds, issue);
    }

    private static Component tradeText(String key) {
        return Component.translatable("screen.regnum-economy.trade." + key);
    }

    private void checkMarketLinks() throws Exception {
        var c=Class.forName("dev.regnum.economy.market.Markets");
        var m=c.getDeclaredMethod("action",String.class,String.class,net.minecraft.network.chat.ClickEvent.Action.class); m.setAccessible(true);
        var action=(Component)m.invoke(null,"buy_action","/market buy 7 1",net.minecraft.network.chat.ClickEvent.Action.SUGGEST_COMMAND);
        require(action.getStyle().getClickEvent().getAction()==net.minecraft.network.chat.ClickEvent.Action.SUGGEST_COMMAND,"Buy link suggests; does not transfer");
        require(action.getStyle().getHoverEvent()!=null,"Market link explains command");
    }
    private void check(Minecraft mc,Screen screen,int[] size) throws Exception {
        screen.init(mc,size[0],size[1]);
        var widgets=screen.children().stream().filter(AbstractWidget.class::isInstance).map(AbstractWidget.class::cast).filter(w -> w.visible).toList();
        for (int i=0;i<widgets.size();i++) {
            var a=widgets.get(i); String context=screen.getClass().getSimpleName()+" "+Arrays.toString(size)+" "+a.getMessage().getString();
            require(a.getX()>=0&&a.getY()>=0&&a.getRight()<=size[0]&&a.getBottom()<=size[1],"Bounds: "+context);
            for (int j=i+1;j<widgets.size();j++) { var b=widgets.get(j);
                require(a.getX()>=b.getRight()||b.getX()>=a.getRight()||a.getY()>=b.getBottom()||b.getY()>=a.getBottom(),"Overlap: "+context+" / "+b.getMessage());
            }
        }
        layouts++;
    }
    private static int[] captureViewport(String capture) {
        if (capture.startsWith("trade") && (capture.endsWith("compact") || capture.endsWith("tooltip"))) {
            return new int[]{320, 240};
        }
        if (isConversation(capture) && capture.endsWith("compact")) return new int[]{320, 240};
        if (capture.endsWith("-mid")) return new int[]{640, 360};
        return new int[]{1100, 760};
    }

    private static boolean isConversation(String capture) {
        return capture.startsWith("talk") || capture.startsWith("bank") || capture.startsWith("city") || capture.startsWith("editor");
    }

    private boolean prepareCapture(Minecraft mc) throws Exception {
        String capture = CAPTURES.get(stage - 2);
        String locale = capture.contains("-uk") ? "uk_ua" : "en_us";
        if (!mc.getLanguageManager().getSelected().equals(locale)) {
            mc.getLanguageManager().setSelected(locale);
            reload = mc.reloadResourcePacks();
            return false;
        }
        if (!reload.isDone()) return false;
        reload.join();
        var window = mc.getWindow();
        int[] viewport = captureViewport(capture);
        if (window.getWidth() != viewport[0] || window.getHeight() != viewport[1]) {
            GLFW.glfwSetWindowSize(window.getWindow(), viewport[0], viewport[1]);
            return false;
        }
        int scaleOption = capture.endsWith("normal") || capture.startsWith("nations-") ? 2 : 0;
        mc.options.guiScale().set(scaleOption);
        mc.resizeDisplay();
        int scale = window.calculateScale(scaleOption, mc.options.forceUnicodeFont().get());
        require(window.getGuiScaledWidth() == Math.ceilDiv(viewport[0], scale)
                        && window.getGuiScaledHeight() == Math.ceilDiv(viewport[1], scale),
                "Minecraft calculated the logical GUI size for " + capture);
        System.out.printf("UI capture %s: %dx%d at GUI scale %d (%dx%d logical)%n", capture,
                viewport[0], viewport[1], scale, window.getGuiScaledWidth(), window.getGuiScaledHeight());

        Screen screen;
        boolean itemTooltip = capture.endsWith("tooltip");
        if (capture.startsWith("trade")) {
            Inventory inventory = new Inventory(null);
            inventory.setItem(0, new ItemStack(Items.TORCH, 16));
            inventory.setItem(1, new ItemStack(Items.COOKED_BEEF, 12));
            inventory.setItem(9, new ItemStack(Items.OAK_LOG, 64));
            var axe = new ItemStack(Items.IRON_AXE);
            axe.setDamageValue(67);
            inventory.setItem(10, axe);
            var menu = tradeMenu(inventory);
            boolean maximum = capture.endsWith("-max");
            boolean countdown = capture.equals("trade-uk-compact") || capture.equals("trade-en-normal");
            boolean issue = capture.endsWith("inventory-warning");
            menu.setState(tradeState(7, maximum ? Long.MAX_VALUE : 100, maximum ? Long.MAX_VALUE : 200,
                    maximum ? Long.MAX_VALUE : 12_345, countdown, !issue, countdown ? 3 : 0,
                    issue ? TradePackets.State.INVENTORY_SPACE : 0));
            menu.setItem(0, 0, new ItemStack(Items.BREAD, 6));
            menu.setItem(1, 0, new ItemStack(Denomination.SILVER.item(), 3));
            menu.setItem(4, 0, new ItemStack(Items.ARROW, 24));
            menu.setItem(9, 0, new ItemStack(Items.IRON_INGOT, 8));
            menu.setItem(10, 0, new ItemStack(Denomination.COPPER.item(), 12));
            menu.setItem(13, 0, new ItemStack(Items.AMETHYST_SHARD, 4));
            var trade = new TradeScreen(menu, inventory,
                    Component.translatable("container.regnum-economy.trade", maximum ? "Long player display name ".repeat(3) : "Alex"));
            if (capture.endsWith("timeout") || capture.endsWith("pending")) {
                set(trade, "submittedRevision", 7L);
                set(trade, "submittedAction", TradePackets.Action.CONFIRM);
                set(trade, "submittedAt", System.currentTimeMillis() - (capture.endsWith("timeout") ? 20_000 : 0));
            }
            screen = trade;
        } else if (capture.equals("nations-kingdom-en")) {
            var overview = new KingdomManagementPayloads.Overview(ID, "Alderhaven", "Alex",
                    ResourceLocation.withDefaultNamespace("overworld"), BlockPos.ZERO, "present", 12, true, false, 2);
            screen = new KingdomManagementScreen(new KingdomManagementPayloads.State(0,
                    KingdomManagementPayloads.OPEN_MENU, null, ID, overview, null, "", true, ID, null));
        } else if (capture.equals("nations-economy-en")) {
            screen = new EconomyScreen(new TitleScreen(), EntityRef.kingdom(ID));
        } else if (capture.startsWith("market")) {
            var market = new MarketScreen(marketState(capture.contains("-uk"), MarketPackets.FILTER_ALL, true));
            if (capture.startsWith("market-post")) {
                var inventory = new Inventory(null);
                inventory.setItem(9, new ItemStack(Items.EMERALD, 12));
                inventory.setItem(10, new ItemStack(Items.OAK_LOG, 64));
                inventory.setItem(0, new ItemStack(Items.BREAD, 3));
                set(market, "testInventory", inventory);
                set(market, "posting", true);
                set(market, "postSlot", 9);
                set(market, "postQuantityValue", "12");
                set(market, "postPriceValue", "40");
            }
            screen = market;
        } else if (capture.startsWith("editor")) {
            var editor = new NpcEditorScreen(editorState(capture.contains("buyer") ? "buyer" : "merchant", capture.contains("-long")));
            int tab = capture.contains("identity") ? NpcEditorScreen.IDENTITY : capture.contains("dialogue") ? NpcEditorScreen.DIALOGUE
                    : capture.contains("catalogue") ? NpcEditorScreen.CATALOGUE : capture.contains("escrow") ? NpcEditorScreen.ESCROW
                    : NpcEditorScreen.OVERVIEW;
            set(editor, "tab", tab);
            if (capture.contains("unsaved")) set(editor, "name", "Hilda the Baker");
            screen = editor;
        } else if (isConversation(capture)) {
            String role = capture.startsWith("bank") ? "banker" : capture.startsWith("city") ? "official" : "merchant";
            screen = new NpcScreen(conversationPage(role, capture.contains("-long")));
        } else if (capture.startsWith("welcome")) {
            screen = new NpcScreen(welcomePage());
        } else {
            ShopView view = capture.startsWith("buyer") ? ShopView.BUYER : capture.startsWith("purchase") ? ShopView.PURCHASE
                    : capture.startsWith("sale") ? ShopView.SALE : ShopView.CATALOGUE;
            screen = new NpcScreen(shopPage(view, true, false, false));
        }
        // The native screens render authoritative-shaped data without a synthetic player's container ticking.
        mc.setScreen(new Screen(Component.literal("UI capture")) {
            private int mouseX = -1, mouseY = -1;
            @Override protected void init() {
                screen.init(mc, width, height);
                if (screen instanceof EconomyScreen economy) {
                    var entity = new EntitySnapshot(EntityRef.kingdom(ID), "Alderhaven", ID, ID, Optional.empty(),
                            Optional.empty(), 0xffa78e61, Optional.empty(), ResourceLocation.withDefaultNamespace("overworld"),
                            BlockPos.ZERO);
                    economy.accept(new EconomyNavigationPayloads.State(0, ApiResult.Status.VALID, Optional.of(entity),
                            "owner", Set.of()));
                }
                if (screen instanceof TradeScreen trade) {
                    try {
                        checkTradeSlots(trade, trade.getMenu(), trade.getMenu().state().seconds() > 0);
                        if (itemTooltip) {
                            var base = net.minecraft.client.gui.screens.inventory.AbstractContainerScreen.class;
                            mouseX = containerOrigin(base, trade, "leftPos") + TradeMenu.OTHER_OFFER_X + 8;
                            mouseY = containerOrigin(base, trade, "topPos") + TradeMenu.OFFER_Y + 8;
                        }
                        if (capture.equals("trade-en-mid")) trade.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0);
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                }
            }
            @Override public void render(net.minecraft.client.gui.GuiGraphics g, int x, int y, float delta) {
                g.fill(0, 0, width, height, 0xff171a1f);
                screen.render(g, mouseX, mouseY, delta);
            }
        });
        return true;
    }

    private static void require(boolean value,String message) { if (!value) throw new AssertionError(message); }
    private static Object get(Object o,String key) throws Exception { var f=o.getClass().getDeclaredField(key); f.setAccessible(true); return f.get(o); }
    private static void set(Object o,String key,Object value) throws Exception { var f=o.getClass().getDeclaredField(key); f.setAccessible(true); f.set(o,value); }
    private static void invoke(Object o,String key) throws Exception { var m=o.getClass().getDeclaredMethod(key); m.setAccessible(true); m.invoke(o); }
}

package dev.regnum.economy.client;

import dev.regnum.economy.money.CoinConversion;
import dev.regnum.economy.money.Denomination;
import dev.regnum.economy.money.WalletMenu;
import dev.regnum.economy.money.WalletPackets;
import dev.sakhno.regnum.ui.client.RegnumUi;
import dev.sakhno.regnum.ui.client.RoyalControlButton;
import dev.sakhno.regnum.ui.client.RoyalGraphics;
import dev.sakhno.regnum.ui.client.RoyalGraphics.Icon;
import dev.sakhno.regnum.ui.client.UiFormats;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

final class WalletScreen extends AbstractContainerScreen<WalletMenu> {
    private static final String TEXT = "screen.regnum-economy.wallet.";
    private static final UUID NONE = new UUID(0, 0);
    private static final Denomination[] COINS = Denomination.values();
    private final List<CoinButton> selection = new ArrayList<>();
    private final int[] physical = new int[COINS.length];
    private long physicalTotal;
    private long shownDepositTotal = -1;
    private EditBox amount;
    private Button deposit, depositAll, withdraw, refresh;
    private int selected;
    private boolean withdrawing;
    private Button depositMode, withdrawMode;
    private long nextRequest, latestRequest, pending, sentAt;
    private boolean needsRefresh;
    private Component feedback = Component.empty();

    WalletScreen(WalletMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 312;
        imageHeight = 218;
        inventoryLabelX = 12;
        inventoryLabelY = 123;
        selected = 27 + inventory.selected;
    }

    @Override
    protected void init() {
        super.init();
        String previous = amount == null ? "" : amount.getValue();
        amount = addRenderableWidget(RegnumUi.field(font, leftPos + 12, topPos + 78, 138,
                Component.translatable(TEXT + "amount")));
        amount.setMaxLength(19);
        amount.setFilter(value -> value.isEmpty() || parse(value) >= 0);
        amount.setValue(previous);
        depositMode = addRenderableWidget(new RegnumUi.RoyalButton(leftPos + 12, topPos + 52, 138,
                Component.translatable(TEXT + "deposit_mode"), b -> { withdrawing = false; updateMode(); }));
        withdrawMode = addRenderableWidget(new RegnumUi.RoyalButton(leftPos + 156, topPos + 52, 138,
                Component.translatable(TEXT + "withdraw_mode"), b -> { withdrawing = true; updateMode(); }));
        deposit = addRenderableWidget(new RegnumUi.RoyalButton(leftPos + 12, topPos + 78, 138,
                Component.translatable(TEXT + "deposit"), button -> send(WalletPackets.Action.DEPOSIT_STACK)));
        shownDepositTotal = -1;
        depositAll = addRenderableWidget(new RegnumUi.RoyalButton(leftPos + 156, topPos + 78, 138,
                Component.translatable(TEXT + "deposit_all"), button -> send(WalletPackets.Action.DEPOSIT_ALL)));
        withdraw = addRenderableWidget(new RegnumUi.RoyalButton(leftPos + 156, topPos + 78, 138,
                Component.translatable(TEXT + "withdraw"), button -> send(WalletPackets.Action.WITHDRAW)));
        refresh = addRenderableWidget(new RoyalControlButton(leftPos + imageWidth - 36, topPos + 30, 24,
                Component.translatable(TEXT + "refresh"), Icon.REFRESH, true,
                button -> send(WalletPackets.Action.REFRESH)));
        addRenderableWidget(new RoyalControlButton(leftPos + imageWidth - 32, topPos + 8, 20,
                Component.translatable(TEXT + "close"), Icon.CLOSE, true, button -> onClose()));
        amount.setHint(Component.translatable(TEXT + "amount"));
        updateMode();
        selection.clear();
        for (int i = 0; i < menu.slots.size(); i++) selection.add(addRenderableWidget(new CoinButton(i)));
    }

    private void updateMode() {
        amount.visible = withdraw.visible = withdrawing;
        amount.active = withdrawing;
        amount.setFocused(withdrawing);
        deposit.visible = depositAll.visible = !withdrawing;
        ((RegnumUi.RoyalButton)depositMode).selected(!withdrawing);
        ((RegnumUi.RoyalButton)withdrawMode).selected(withdrawing);
        setFocused(withdrawing ? amount : depositMode);
    }

    private Component preview() {
        if (withdrawing) {
            long copper = parse(amount.getValue());
            return copper <= 0 ? Component.translatable(TEXT + "withdraw_help")
                    : Component.translatable(TEXT + "withdraw_preview", coinCount(copper, Denomination.GOLD), coinCount(copper, Denomination.SILVER),
                            coinCount(copper, Denomination.COPPER));
        }
        ItemStack stack = menu.slots.get(selected).getItem();
        Denomination coin = Denomination.of(stack);
        return coin == null ? Component.translatable(TEXT + "select")
                : Component.translatable(TEXT + "preview", (long)stack.getCount() * coin.copperValue(), stack.getCount(), stack.getHoverName());
    }

    private static long coinCount(long copper, Denomination coin) {
        return switch (coin) {
            case GOLD -> copper / coin.copperValue();
            case SILVER -> copper % Denomination.GOLD.copperValue() / coin.copperValue();
            case COPPER -> copper % Denomination.SILVER.copperValue();
        };
    }

    private static long parse(String text) {
        if (text.isEmpty() || !text.chars().allMatch(value -> value >= '0' && value <= '9')) return -1;
        try { return Long.parseLong(text); } catch (NumberFormatException ignored) { return -1; }
    }

    private void send(int action) {
        WalletPackets.State state = menu.state();
        if (pending != 0 || nextRequest == Long.MAX_VALUE || !ClientPlayNetworking.canSend(WalletPackets.Action.TYPE)) return;
        if (action != WalletPackets.Action.REFRESH && (state == null || needsRefresh)) return;
        if (action == WalletPackets.Action.WITHDRAW && parse(amount.getValue()) < 1) return;
        pending = latestRequest = ++nextRequest;
        sentAt = System.currentTimeMillis();
        int inventorySlot = selected < 0 ? -1 : menu.slots.get(selected).getContainerSlot();
        ClientPlayNetworking.send(new WalletPackets.Action(menu.containerId, state == null ? NONE : state.session(),
                state == null ? 0 : state.revision(), pending, action, inventorySlot, parse(amount.getValue())));
    }

    void accept(WalletPackets.State state) {
        if (state.menuId() != menu.containerId || state.request() != 0 && state.request() != latestRequest) return;
        menu.setState(state);
        if (state.request() == 0) return;
        pending = 0;
        needsRefresh = state.result() == CoinConversion.Result.STALE.ordinal()
                || state.result() == CoinConversion.Result.SESSION_MISMATCH.ordinal()
                || state.result() == CoinConversion.Result.UNAVAILABLE.ordinal();
        feedback = state.result() >= 0 && state.result() < CoinConversion.Result.values().length
                ? Component.translatable("message.regnum-economy.wallet."
                    + CoinConversion.Result.values()[state.result()].name().toLowerCase(Locale.ROOT))
                : Component.translatable(TEXT + "updated");
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        if (pending != 0 && System.currentTimeMillis() - sentAt > 10_000) {
            pending = 0;
            needsRefresh = true;
            feedback = Component.translatable(TEXT + "timeout");
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        for (CoinButton slot : selection) {
            if (slot.isMouseOver(x, y)) {
                if (button == 0) slot.mouseClicked(x, y, button);
                return true; // Selection never falls through to vanilla pickup, drag or cloning.
            }
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (amount.visible && amount.isFocused() && key != GLFW.GLFW_KEY_ESCAPE && key != GLFW.GLFW_KEY_TAB) {
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) setFocused(withdraw);
            else amount.keyPressed(key, scanCode, modifiers);
            return true;
        }
        int movement = switch (key) {
            case GLFW.GLFW_KEY_LEFT -> -1;
            case GLFW.GLFW_KEY_RIGHT -> 1;
            case GLFW.GLFW_KEY_UP -> -9;
            case GLFW.GLFW_KEY_DOWN -> 9;
            default -> 0;
        };
        if (movement != 0 && !withdrawing) {
            selected = selected == 36 ? 8 : selected == 8 && movement == -9 ? 36
                    : Math.floorMod(selected + movement, 36);
            setFocused(selection.get(selected));
            return true;
        }
        if (minecraft.options.keyDrop.matches(key, scanCode) || minecraft.options.keySwapOffhand.matches(key, scanCode)
                || minecraft.options.keyPickItem.matches(key, scanCode)) return true;
        for (var hotbar : minecraft.options.keyHotbarSlots) if (hotbar.matches(key, scanCode)) return true;
        return super.keyPressed(key, scanCode, modifiers);
    }

    @Override
    public void render(GuiGraphics graphics, int x, int y, float delta) {
        WalletPackets.State state = menu.state();
        boolean ready = state != null && pending == 0 && !needsRefresh;
        deposit.active = !withdrawing && ready && selected >= 0 && Denomination.of(menu.slots.get(selected).getItem()) != null;
        updateCoinCounts();
        depositAll.active = !withdrawing && ready && physicalTotal > 0;
        withdraw.active = withdrawing && ready && parse(amount.getValue()) > 0 && parse(amount.getValue()) <= state.balance();
        refresh.active = pending == 0;
        if (shownDepositTotal != physicalTotal) {
            shownDepositTotal = physicalTotal;
            depositAll.setTooltip(Tooltip.create(Component.translatable(TEXT + "deposit_all_preview", CoinText.exact(physicalTotal))));
        }
        amount.setEditable(withdrawing && pending == 0);
        selection.forEach(CoinButton::update);
        super.render(graphics, x, y, delta);
        for (CoinButton slot : selection) if (slot.isMouseOver(x, y))
            RegnumUi.tooltip(graphics, font, font.split(slot.getMessage().copy().append("\n")
                    .append(Component.translatable(TEXT + "selection_help")), Math.min(200, width - 24)), x, y, 6);
        if (x >= leftPos + 12 && x < leftPos + imageWidth - 48) {
            if (x < leftPos + 150 && y >= topPos + 103 && y < topPos + 114) RegnumUi.tooltip(graphics, font, preview(), x, y);
            else if (x < leftPos + 150 && y >= topPos + 114 && y < topPos + 123) RegnumUi.tooltip(graphics, font, pending != 0 ? Component.translatable(TEXT + "pending") : feedback, x, y);
            else if (state != null && y >= topPos + 30 && y < topPos + 48) RegnumUi.tooltip(graphics, font, Component.translatable("screen.regnum-economy.balance", state.balance()), x, y);
        }
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float delta, int x, int y) {
        EconomyArt.folio(graphics, font, title, leftPos, topPos, imageWidth, imageHeight, Icon.COINS, EconomyArt.LEDGER);
        RoyalGraphics.panel(graphics, leftPos + 10, topPos + 29, imageWidth - 52, 21);
        RoyalGraphics.panel(graphics, leftPos + 182, topPos + 103, 118, 103);
        for (Slot slot : menu.slots) {
            int sx = leftPos + slot.x - 1, sy = topPos + slot.y - 1;
            graphics.fill(sx, sy, sx + 18, sy + 18, RegnumUi.BORDER);
            graphics.fill(sx + 1, sy + 1, sx + 17, sy + 17, RegnumUi.RECESS);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int x, int y) {
        WalletPackets.State state = menu.state();
        if (state != null) fitted(graphics, Component.translatable(TEXT + "virtual_balance",
                UiFormats.number(state.balance())), 17, 36, imageWidth - 64);
        else fitted(graphics, Component.translatable(TEXT + "pending"), 16, 35, imageWidth - 60);
        long withdrawal = withdrawing ? parse(amount.getValue()) : -1;
        boolean breakdown = withdrawal > 0;
        Component amountSummary = breakdown
                ? Component.translatable(TEXT + "withdraw_amount", UiFormats.number(withdrawal))
                : withdrawing ? preview() : depositSummary();
        fitted(graphics, amountSummary, 12, 103, 162);
        RoyalGraphics.line(graphics, font, Component.translatable(TEXT + (breakdown ? "withdraw_breakdown" : "physical_coins")),
                190, 110, 100, RoyalGraphics.GOLD);
        drawCoin(graphics, Denomination.GOLD, 124, breakdown ? coinCount(withdrawal, Denomination.GOLD) : physical[Denomination.GOLD.ordinal()]);
        drawCoin(graphics, Denomination.SILVER, 150, breakdown ? coinCount(withdrawal, Denomination.SILVER) : physical[Denomination.SILVER.ordinal()]);
        drawCoin(graphics, Denomination.COPPER, 176, breakdown ? coinCount(withdrawal, Denomination.COPPER) : physical[Denomination.COPPER.ordinal()]);
        fitted(graphics, pending != 0 ? Component.translatable(TEXT + "pending") : feedback, 12, 114, 138);
        graphics.drawString(font, RegnumUi.ellipsize(font, Component.translatable(TEXT + "selection_mode"), 162),
                inventoryLabelX, inventoryLabelY, RegnumUi.MUTED, false);
    }

    private Component depositSummary() {
        ItemStack stack = menu.slots.get(selected).getItem();
        Denomination coin = Denomination.of(stack);
        return coin == null ? Component.translatable(TEXT + "select")
                : Component.translatable(TEXT + "deposit_amount", UiFormats.number((long) stack.getCount() * coin.copperValue()));
    }

    private void drawCoin(GuiGraphics g, Denomination coin, int y, long count) {
        RoyalGraphics.panel(g, 188, y, 106, 23);
        g.renderItem(coin.item().getDefaultInstance(), 192, y + 3);
        RoyalGraphics.line(g, font, coin.item().getDescription(), 213, y + 3, 75, RoyalGraphics.INK);
        RoyalGraphics.line(g, font, UiFormats.number(count), 213, y + 12, 75, RoyalGraphics.GOLD);
    }

    private void updateCoinCounts() {
        java.util.Arrays.fill(physical, 0);
        physicalTotal = 0;
        for (Slot slot : menu.slots) {
            var coin = Denomination.of(slot.getItem());
            if (coin == null) continue;
            physical[coin.ordinal()] += slot.getItem().getCount();
            physicalTotal += (long) slot.getItem().getCount() * coin.copperValue();
        }
    }

    private void fitted(GuiGraphics graphics, Component text, int x, int y, int width) {
        graphics.drawString(font, RegnumUi.ellipsize(font, text, width), x, y, RegnumUi.INK, false);
    }

    @Override public Component getNarrationMessage() {
        return title.copy().append(". ").append(menu.state() == null ? Component.translatable(TEXT + "pending")
                : Component.translatable("screen.regnum-economy.balance", menu.state().balance())).append(". ").append(preview()).append(". ").append(feedback);
    }

    private final class CoinButton extends AbstractButton {
        private final int index;
        private ItemStack last = ItemStack.EMPTY;
        private boolean chosen;

        CoinButton(int index) {
            super(leftPos + menu.slots.get(index).x - 1, topPos + menu.slots.get(index).y - 1, 18, 18, Component.empty());
            this.index = index;
            update();
        }

        void update() {
            active = !withdrawing;
            ItemStack stack = menu.slots.get(index).getItem();
            if (getMessage().getString().isEmpty() || chosen != (selected == index) || !ItemStack.matches(last, stack)) {
                last = stack.copy();
                chosen = selected == index;
                setMessage(Component.translatable(TEXT + (chosen ? "selected_stack" : "select_stack"),
                        index + 1, stack.isEmpty() ? Component.translatable(TEXT + "empty") : stack.getHoverName(), stack.getCount()));
                setTooltip(null);
            }
        }

        @Override public void onPress() { selected = index; WalletScreen.this.setFocused(this); }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            output.add(NarratedElementType.TITLE, getMessage());
            output.add(NarratedElementType.USAGE, Component.translatable(TEXT + "selection_help"));
        }

        @Override
        protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
            if (!withdrawing && (chosen || isHoveredOrFocused())) {
                int x = getX(), y = getY(), color = chosen ? RegnumUi.GOLD : RegnumUi.INK;
                graphics.fill(x, y, x + 18, y + 1, color);
                graphics.fill(x, y + 17, x + 18, y + 18, color);
                graphics.fill(x, y, x + 1, y + 18, color);
                graphics.fill(x + 17, y, x + 18, y + 18, color);
            }
        }
    }
}

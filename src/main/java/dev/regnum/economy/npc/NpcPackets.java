package dev.regnum.economy.npc;

import dev.regnum.economy.RegnumEconomy;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.item.ItemStack;

public final class NpcPackets {
    /** Replies on a conversation page. */
    public static final int MAX_CHOICES = 8;
    public static final int SHOP_PAGE_SIZE = 5;
    public static final int MAX_LOTS = 64;
    /** Labeled rows on an information page (bank, city). */
    public static final int MAX_INFO = 6;

    private NpcPackets() { }

    static void register() {
        PayloadTypeRegistry.playC2S().register(Select.TYPE, Select.CODEC);
        PayloadTypeRegistry.playS2C().register(Page.TYPE, Page.CODEC);
        NpcEditor.register();
    }

    public record Select(UUID token, int choice, String input) implements CustomPacketPayload {
        public static final Type<Select> TYPE = new Type<>(RegnumEconomy.id("npc_select"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Select> CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, Select::token, ByteBufCodecs.VAR_INT, Select::choice,
                ByteBufCodecs.stringUtf8(RegnumNpc.DIALOGUE_LIMIT), Select::input, Select::new);

        @Override public Type<Select> type() { return TYPE; }
    }

    public enum ShopView { CATALOGUE, BUYER, PURCHASE, SALE }

    /** New actions are appended so existing ordinals keep their meaning. */
    public enum ShopAction { FIRST, SECOND, THIRD, BUY, SELL, PREVIOUS, NEXT, BACK, CANCEL, CONFIRM, FOURTH, FIFTH, LESS, MORE, AGAIN;
        public static final List<ShopAction> LISTINGS = List.of(FIRST, SECOND, THIRD, FOURTH, FIFTH);
    }

    /** Actions on a shop page: each action appears at most once (a full catalogue page uses 11). */
    public static final int MAX_SHOP_CHOICES = ShopAction.values().length;

    /**
     * @param prices  per visible listing: the ask in a catalogue, the bid for a buyer
     * @param lots    lots in a review (quantity, ask and bid are already multiplied by it)
     * @param maxLots largest number of lots the server would currently accept
     * @param stocks  per visible listing: current stock for catalogue ask listings, or -1 when not applicable
     */
    public record Shop(ShopView view, long wallet, List<ItemStack> listings, int selected, int page, int pages,
                       int quantity, int stock, int matching, long ask, long bid, Component buyIssue,
                       Component sellIssue, List<ShopAction> actions, List<Long> prices, int lots, int maxLots,
                       List<Integer> stocks) {
        private static final StreamCodec<RegistryFriendlyByteBuf, List<ItemStack>> LISTINGS =
                ItemStack.STREAM_CODEC.apply(ByteBufCodecs.list(SHOP_PAGE_SIZE));

        public Shop(ShopView view, long wallet, List<ItemStack> listings, int selected, int page, int pages,
                    int quantity, int stock, int matching, long ask, long bid, Component buyIssue,
                    Component sellIssue, List<ShopAction> actions) {
            this(view, wallet, listings, selected, page, pages, quantity, stock, matching, ask, bid, buyIssue, sellIssue,
                    actions, List.of(), 1, 1, List.of());
        }

        public Shop(ShopView view, long wallet, List<ItemStack> listings, int selected, int page, int pages,
                    int quantity, int stock, int matching, long ask, long bid, Component buyIssue,
                    Component sellIssue, List<ShopAction> actions, List<Long> prices, int lots, int maxLots) {
            this(view, wallet, listings, selected, page, pages, quantity, stock, matching, ask, bid, buyIssue, sellIssue,
                    actions, prices, lots, maxLots, List.of());
        }

        private void write(RegistryFriendlyByteBuf buffer) {
            buffer.writeEnum(view);
            buffer.writeVarLong(wallet);
            LISTINGS.encode(buffer, listings);
            buffer.writeVarInt(selected);
            buffer.writeVarInt(page);
            buffer.writeVarInt(pages);
            buffer.writeVarInt(quantity);
            buffer.writeVarInt(stock);
            buffer.writeVarInt(matching);
            buffer.writeVarLong(ask);
            buffer.writeVarLong(bid);
            ComponentSerialization.STREAM_CODEC.encode(buffer, buyIssue);
            ComponentSerialization.STREAM_CODEC.encode(buffer, sellIssue);
            buffer.writeCollection(actions, (buf, action) -> buf.writeEnum(action));
            buffer.writeCollection(prices, (buf, price) -> buf.writeVarLong(price));
            buffer.writeVarInt(lots);
            buffer.writeVarInt(maxLots);
            buffer.writeCollection(stocks, (buf, count) -> buf.writeVarInt(count));
        }

        private static Shop read(RegistryFriendlyByteBuf buffer) {
            return new Shop(buffer.readEnum(ShopView.class), buffer.readVarLong(), LISTINGS.decode(buffer),
                    buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt(),
                    buffer.readVarInt(), buffer.readVarLong(), buffer.readVarLong(),
                    ComponentSerialization.STREAM_CODEC.decode(buffer), ComponentSerialization.STREAM_CODEC.decode(buffer),
                    buffer.readCollection(net.minecraft.network.FriendlyByteBuf.limitValue(java.util.ArrayList::new, MAX_SHOP_CHOICES),
                            buf -> buf.readEnum(ShopAction.class)),
                    buffer.readCollection(net.minecraft.network.FriendlyByteBuf.limitValue(java.util.ArrayList::new, SHOP_PAGE_SIZE),
                            buf -> buf.readVarLong()),
                    buffer.readVarInt(), buffer.readVarInt(),
                    buffer.readCollection(net.minecraft.network.FriendlyByteBuf.limitValue(java.util.ArrayList::new, SHOP_PAGE_SIZE),
                            buf -> buf.readVarInt()));
        }

        public boolean review() { return view == ShopView.PURCHASE || view == ShopView.SALE; }

        public long price(int listing) { return listing < prices.size() ? prices.get(listing) : 0; }

        public int stock(int listing) { return listing < stocks.size() ? stocks.get(listing) : -1; }
    }

    /**
     * One labeled row of an information page.
     *
     * @param coins a copper amount shown as gold, silver and copper (exact copper on hover), or -1 to show {@code value}
     */
    public record InfoRow(Component label, Component value, long coins) {
        static final StreamCodec<RegistryFriendlyByteBuf, InfoRow> CODEC = StreamCodec.composite(
                ComponentSerialization.STREAM_CODEC, InfoRow::label, ComponentSerialization.STREAM_CODEC, InfoRow::value,
                ByteBufCodecs.VAR_LONG, InfoRow::coins, InfoRow::new);

        public static InfoRow text(Component label, Component value) { return new InfoRow(label, value, -1); }
        public static InfoRow coins(Component label, long copper) { return new InfoRow(label, Component.empty(), copper); }
    }

    /**
     * Who the player is talking to. Only presentation: the server never reads it back.
     *
     * @param entity      network ID of the NPC entity, for a live portrait when it is loaded on the client
     * @param appearance  skin ID for the fallback portrait
     * @param affiliation city, kingdom or wilderness line under the name
     */
    public record Speaker(int entity, String appearance, Component affiliation) {
        public static final Speaker NONE = new Speaker(-1, NpcAppearance.DEFAULT.id(), Component.empty());
        static final StreamCodec<RegistryFriendlyByteBuf, Speaker> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Speaker::entity, ByteBufCodecs.stringUtf8(32), Speaker::appearance,
                ComponentSerialization.STREAM_CODEC, Speaker::affiliation, Speaker::new);
    }

    /**
     * One NPC page: a conversation (speaker, text, labeled rows, replies) or, with {@code shop}, a catalogue.
     * Configuration is not a page any more: it is the editor ({@link NpcEditor}).
     *
     * @param primary index of the recommended next choice, or -1
     * @param back    index of the choice that returns to the previous page (drawn as a small control), or -1
     */
    public record Page(UUID token, Component name, Component role, Component body, ItemStack item,
                       List<Component> choices, Shop shop, int primary, Speaker speaker, List<InfoRow> info, int back)
            implements CustomPacketPayload {
        // v3: listing prices, lot multiples, primary choice and offer forms.
        // v4: speaker (portrait entity, skin, affiliation), labeled information rows and the back choice;
        //     input fields and offer forms removed (the editor has its own packets).
        // v5: per-listing stock counts for catalogue display.
        public static final Type<Page> TYPE = new Type<>(RegnumEconomy.id("npc_page_v5"));
        private static final StreamCodec<RegistryFriendlyByteBuf, List<InfoRow>> INFO = InfoRow.CODEC.apply(ByteBufCodecs.list(MAX_INFO));
        private static final StreamCodec<RegistryFriendlyByteBuf, List<Component>> CHOICES =
                ComponentSerialization.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_SHOP_CHOICES));

        public Page {
            if (info.size() > MAX_INFO) throw new IllegalArgumentException("Too many NPC information rows");
            if (choices.size() > (shop == null ? MAX_CHOICES : MAX_SHOP_CHOICES)) {
                throw new IllegalArgumentException("Too many NPC choices");
            }
            info = List.copyOf(info);
        }

        /** A catalogue page. */
        public Page(UUID token, Component name, Component role, Component body, ItemStack item, List<Component> choices, Shop shop) {
            this(token, name, role, body, item, choices, shop, -1, Speaker.NONE, List.of(), -1);
        }

        public static final StreamCodec<RegistryFriendlyByteBuf, Page> CODEC =
                StreamCodec.of((buffer, page) -> {
                    buffer.writeUUID(page.token());
                    ComponentSerialization.STREAM_CODEC.encode(buffer, page.name());
                    ComponentSerialization.STREAM_CODEC.encode(buffer, page.role());
                    ComponentSerialization.STREAM_CODEC.encode(buffer, page.body());
                    ItemStack.OPTIONAL_STREAM_CODEC.encode(buffer, page.item());
                    CHOICES.encode(buffer, page.choices());
                    buffer.writeBoolean(page.shop() != null);
                    if (page.shop() != null) page.shop().write(buffer);
                    buffer.writeVarInt(page.primary());
                    Speaker.CODEC.encode(buffer, page.speaker());
                    INFO.encode(buffer, page.info());
                    buffer.writeVarInt(page.back());
                }, buffer -> new Page(buffer.readUUID(), ComponentSerialization.STREAM_CODEC.decode(buffer),
                        ComponentSerialization.STREAM_CODEC.decode(buffer), ComponentSerialization.STREAM_CODEC.decode(buffer),
                        ItemStack.OPTIONAL_STREAM_CODEC.decode(buffer), CHOICES.decode(buffer),
                        buffer.readBoolean() ? Shop.read(buffer) : null, buffer.readVarInt(), Speaker.CODEC.decode(buffer),
                        INFO.decode(buffer), buffer.readVarInt()));

        @Override public Type<Page> type() { return TYPE; }
    }
}

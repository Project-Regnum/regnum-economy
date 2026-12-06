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
    public static final int MAX_CHOICES = 8;
    public static final int SHOP_PAGE_SIZE = 5;
    public static final int MAX_LOTS = 64;
    /** Page.form values: the client shows labeled offer fields and sends "quantity ask bid". */
    public static final int FORM_NONE = 0, FORM_MERCHANT_OFFER = 1, FORM_BUYER_OFFER = 2;
    /** Labeled rows on an information page (bank, city). */
    public static final int MAX_INFO = 6;

    private NpcPackets() { }

    static void register() {
        PayloadTypeRegistry.playC2S().register(Select.TYPE, Select.CODEC);
        PayloadTypeRegistry.playS2C().register(Page.TYPE, Page.CODEC);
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

    /**
     * @param prices per visible listing: the ask in a catalogue, the bid for a buyer
     * @param lots   lots in a review (quantity, ask and bid are already multiplied by it)
     * @param maxLots largest number of lots the server would currently accept
     */
    public record Shop(ShopView view, long wallet, List<ItemStack> listings, int selected, int page, int pages,
                       int quantity, int stock, int matching, long ask, long bid, Component buyIssue,
                       Component sellIssue, List<ShopAction> actions, List<Long> prices, int lots, int maxLots) {
        private static final StreamCodec<RegistryFriendlyByteBuf, List<ItemStack>> LISTINGS =
                ItemStack.STREAM_CODEC.apply(ByteBufCodecs.list(SHOP_PAGE_SIZE));

        public Shop(ShopView view, long wallet, List<ItemStack> listings, int selected, int page, int pages,
                    int quantity, int stock, int matching, long ask, long bid, Component buyIssue,
                    Component sellIssue, List<ShopAction> actions) {
            this(view, wallet, listings, selected, page, pages, quantity, stock, matching, ask, bid, buyIssue, sellIssue,
                    actions, List.of(), 1, 1);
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
        }

        private static Shop read(RegistryFriendlyByteBuf buffer) {
            return new Shop(buffer.readEnum(ShopView.class), buffer.readVarLong(), LISTINGS.decode(buffer),
                    buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt(),
                    buffer.readVarInt(), buffer.readVarLong(), buffer.readVarLong(),
                    ComponentSerialization.STREAM_CODEC.decode(buffer), ComponentSerialization.STREAM_CODEC.decode(buffer),
                    buffer.readCollection(net.minecraft.network.FriendlyByteBuf.limitValue(java.util.ArrayList::new, MAX_CHOICES),
                            buf -> buf.readEnum(ShopAction.class)),
                    buffer.readCollection(net.minecraft.network.FriendlyByteBuf.limitValue(java.util.ArrayList::new, SHOP_PAGE_SIZE),
                            buf -> buf.readVarLong()),
                    buffer.readVarInt(), buffer.readVarInt());
        }

        public boolean review() { return view == ShopView.PURCHASE || view == ShopView.SALE; }

        public long price(int listing) { return listing < prices.size() ? prices.get(listing) : 0; }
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
     * @param primary index of the recommended next choice, or -1
     * @param form    {@link #FORM_NONE}, {@link #FORM_MERCHANT_OFFER} or {@link #FORM_BUYER_OFFER}
     * @param back    index of the choice that returns to the previous page (drawn as a small control), or -1
     */
    public record Page(UUID token, Component name, Component role, Component body, ItemStack item,
                       List<Component> choices, int inputLimit, Component inputHint, String inputValue, Shop shop,
                       int primary, int form, Speaker speaker, List<InfoRow> info, int back)
            implements CustomPacketPayload {
        // v3: listing prices, lot multiples, primary choice and offer forms.
        // v4: speaker (portrait entity, skin, affiliation), labeled information rows and the back choice.
        public static final Type<Page> TYPE = new Type<>(RegnumEconomy.id("npc_page_v4"));
        private static final StreamCodec<RegistryFriendlyByteBuf, List<InfoRow>> INFO = InfoRow.CODEC.apply(ByteBufCodecs.list(MAX_INFO));

        public Page {
            if (info.size() > MAX_INFO) throw new IllegalArgumentException("Too many NPC information rows");
            info = List.copyOf(info);
        }

        public Page(UUID token, Component name, Component role, Component body, ItemStack item,
                    List<Component> choices, int inputLimit, Component inputHint, String inputValue, Shop shop,
                    int primary, int form) {
            this(token, name, role, body, item, choices, inputLimit, inputHint, inputValue, shop, primary, form,
                    Speaker.NONE, List.of(), -1);
        }
        private static final StreamCodec<RegistryFriendlyByteBuf, List<Component>> CHOICES =
                ComponentSerialization.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_CHOICES));

        public Page(UUID token, Component name, Component role, Component body, ItemStack item,
                    List<Component> choices, int inputLimit, Component inputHint, String inputValue) {
            this(token, name, role, body, item, choices, inputLimit, inputHint, inputValue, null, -1, FORM_NONE);
        }

        public Page(UUID token, Component name, Component role, Component body, ItemStack item,
                    List<Component> choices, int inputLimit, Component inputHint, String inputValue, Shop shop) {
            this(token, name, role, body, item, choices, inputLimit, inputHint, inputValue, shop, -1, FORM_NONE);
        }

        public static final StreamCodec<RegistryFriendlyByteBuf, Page> CODEC =
                StreamCodec.of((buffer, page) -> {
                    buffer.writeUUID(page.token());
                    ComponentSerialization.STREAM_CODEC.encode(buffer, page.name());
                    ComponentSerialization.STREAM_CODEC.encode(buffer, page.role());
                    ComponentSerialization.STREAM_CODEC.encode(buffer, page.body());
                    ItemStack.OPTIONAL_STREAM_CODEC.encode(buffer, page.item());
                    CHOICES.encode(buffer, page.choices());
                    buffer.writeVarInt(page.inputLimit());
                    ComponentSerialization.STREAM_CODEC.encode(buffer, page.inputHint());
                    buffer.writeUtf(page.inputValue(), RegnumNpc.DIALOGUE_LIMIT);
                    buffer.writeBoolean(page.shop() != null);
                    if (page.shop() != null) page.shop().write(buffer);
                    buffer.writeVarInt(page.primary());
                    buffer.writeVarInt(page.form());
                    Speaker.CODEC.encode(buffer, page.speaker());
                    INFO.encode(buffer, page.info());
                    buffer.writeVarInt(page.back());
                }, buffer -> new Page(buffer.readUUID(), ComponentSerialization.STREAM_CODEC.decode(buffer),
                        ComponentSerialization.STREAM_CODEC.decode(buffer), ComponentSerialization.STREAM_CODEC.decode(buffer),
                        ItemStack.OPTIONAL_STREAM_CODEC.decode(buffer), CHOICES.decode(buffer),
                        buffer.readVarInt(), ComponentSerialization.STREAM_CODEC.decode(buffer),
                        buffer.readUtf(RegnumNpc.DIALOGUE_LIMIT), buffer.readBoolean() ? Shop.read(buffer) : null,
                        buffer.readVarInt(), buffer.readVarInt(), Speaker.CODEC.decode(buffer), INFO.decode(buffer),
                        buffer.readVarInt()));

        @Override public Type<Page> type() { return TYPE; }
    }
}

package dev.regnum.economy.money;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.regnum.economy.TestPlayers;
import dev.regnum.economy.integration.NationsAccess;
import dev.sakhno.regnum.nations.api.v1.*;
import dev.sakhno.regnum.nations.block.*;
import dev.sakhno.regnum.nations.kingdom.KingdomService;
import java.util.*;
import java.nio.file.Files;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.*;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public final class EconomyIntegrationTests implements FabricGameTest {
    @GameTest(template = EMPTY_STRUCTURE, batch = "economy_integration")
    public void adminDebitCommitsOnlyWalletAndPreservesGrantAccounting(GameTestHelper h) throws Exception {
        var admin = TestPlayers.create(h);
        var target = TestPlayers.create(h);
        var server = h.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        // GameTest mocks share a name, so select exactly one by distance from a known position.
        target.setPos(Vec3.atCenterOf(h.absolutePos(BlockPos.ZERO).above(4)));
        var console = server.createCommandSourceStack().withPosition(target.position());
        var operator = admin.createCommandSourceStack().withPermission(2).withPosition(target.position());
        String debit = "economy debit @p[distance=..1] ";
        String grant = "economy grant @p[distance=..1] ";
        var physical = new ItemStack(Denomination.SILVER.item(), 3);
        target.getInventory().setItem(0, physical.copy());
        try {
            dispatcher.execute("gamerule regnumEconomyIssuanceEnabled true", console);
            dispatcher.execute("gamerule regnumEconomyIssuanceDailyPlayerLimit 1000", console);
            h.assertTrue(dispatcher.execute(grant + "1000", console) == 1, "Grant uses up the daily allowance");
            for (String invalid : List.of("0", "-1", "1.5", "foo", "9223372036854775808")) {
                try {
                    dispatcher.execute(debit + invalid, operator);
                    h.fail("Expected invalid debit amount to be rejected: " + invalid);
                } catch (CommandSyntaxException expected) { }
            }
            h.assertTrue(dispatcher.execute("economy debit " + target.getGameProfile().getName() + " 1",
                            target.createCommandSourceStack().withPermission(0)) == 0 && CoinBalances.get(target) == 1000,
                    "A normal player is denied debit before any target is resolved");
            h.assertTrue(dispatcher.execute(debit + "1001", operator) == 0 && CoinBalances.get(target) == 1000,
                    "Insufficient funds leave the full balance in place");
            target.containerMenu = WalletMenu.type().create(7, target.getInventory());
            try {
                h.assertTrue(dispatcher.execute(debit + "1", operator) == 0 && CoinBalances.get(target) == 1000,
                        "An open menu prevents a debit checkpoint");
            } finally {
                target.containerMenu = target.inventoryMenu;
            }
            try (var existing = WalletPersistence.begin(admin)) {
                h.assertTrue(dispatcher.execute(debit + "1", operator) == 0 && CoinBalances.get(target) == 1000,
                        "The command cannot nest inside even an unrelated wallet operation");
            }

            var root = server.getWorldPath(LevelResource.ROOT);
            var playerFile = root.resolve("playerdata").resolve(target.getStringUUID() + ".dat");
            var data = root.resolve("data");
            var backup = root.resolve("data-debit-test-fixture");
            byte[] before = Files.readAllBytes(playerFile);
            Files.move(data, backup);
            try {
                Files.createFile(data);
                h.assertTrue(dispatcher.execute(debit + "500", operator) == 0,
                        "A filesystem error before journal commit rejects the debit");
            } finally {
                Files.deleteIfExists(data);
                Files.move(backup, data);
            }
            h.assertTrue(CoinBalances.get(target) == 1000 && Arrays.equals(before, Files.readAllBytes(playerFile)),
                    "Rollback preserves both wallet copies");

            dispatcher.execute("gamerule regnumEconomyIssuanceEnabled false", console);
            h.assertTrue(dispatcher.execute(debit + "500", operator) == 1 && CoinBalances.get(target) == 500
                            && dispatcher.execute(grant + "1", console) == 0,
                    "Debit works while issuance is disabled and grant still observes the switch");
            dispatcher.execute("gamerule regnumEconomyIssuanceEnabled true", console);
            h.assertTrue(dispatcher.execute(grant + "1", console) == 0,
                    "Debit never restores the historical daily issuance allowance");
            h.assertTrue(dispatcher.execute(debit + "500", console) == 1 && CoinBalances.get(target) == 0
                            && CoinBalances.get(admin) == 0 && ItemStack.matches(target.getMainHandItem(), physical),
                    "A full console debit destroys only the virtual balance");
            var reloaded = new ServerPlayer(server, h.getLevel(), target.getGameProfile(), ClientInformation.createDefault());
            TestPlayers.connect(reloaded);
            reloaded.load(NbtIo.readCompressed(playerFile, NbtAccounter.unlimitedHeap()));
            h.assertTrue(CoinBalances.get(reloaded) == 0 && ItemStack.matches(reloaded.getMainHandItem(), physical),
                    "Reload reads zero balance and the original coins");
        } finally {
            dispatcher.execute("gamerule regnumEconomyIssuanceEnabled false", console);
            dispatcher.execute("gamerule regnumEconomyIssuanceDailyPlayerLimit 10000000", console);
        }
        h.succeed();
    }

    @GameTest(template=EMPTY_STRUCTURE,batch="economy_integration")
    public void nationsOwnershipAndFinancialPolicyAreResolvedThroughPublicApi(GameTestHelper h) throws Exception {
        var owner=dev.regnum.economy.TestPlayers.create(h); var outsider=dev.regnum.economy.TestPlayers.create(h);
        var level=h.getLevel(); var pos=new BlockPos(8100008,64,8100008); owner.setPos(Vec3.atCenterOf(pos));
        level.setBlockAndUpdate(pos,ModBlocks.CITY_OBELISK.defaultBlockState());
        var service=KingdomService.get(level.getServer()); var block=(CityObeliskBlockEntity)level.getBlockEntity(pos);
        service.cities().select(owner,pos); var city=service.cities().found(owner,block.getObeliskId(),"Economy Integration",2);
        var ref=EntityRef.city(city.id()); var api=NationsApi.get(level.getServer());
        h.assertTrue(NationsAccess.installed()&&NationsAccess.cityAt(level,pos).id().equals(city.id())
                &&api.claims(city.id()).value().orElseThrow().size()==1,"Economy resolves the exact Nations city and claims");
        h.assertTrue(NationsAccess.permits(owner,ref,EconomyPermission.ECONOMY_WITHDRAW_TREASURY)
                &&!NationsAccess.permits(outsider,ref,EconomyPermission.ECONOMY_WITHDRAW_TREASURY),"City leadership grants financial authority only to its owner");
        service.citizenship().invite(owner,outsider); service.citizenship().accept(outsider,city.id());
        h.assertTrue(!NationsAccess.permits(outsider,ref,EconomyPermission.ECONOMY_VIEW_TREASURY),"Citizens receive no financial defaults");
        h.assertTrue(api.setRolePermissions(owner,ref,"CITIZEN",Set.of(EconomyPermission.ECONOMY_VIEW_TREASURY)).valid(),"Owner can explicitly authorize viewing");
        h.assertTrue(NationsAccess.permits(outsider,ref,EconomyPermission.ECONOMY_VIEW_TREASURY)
                &&!NationsAccess.permits(outsider,ref,EconomyPermission.ECONOMY_WITHDRAW_TREASURY),"Policy grants only the selected capability");
        service.citizenship().kick(owner,outsider.getUUID());
        h.assertTrue(!NationsAccess.permits(outsider,ref,EconomyPermission.ECONOMY_VIEW_TREASURY),"Removal immediately revokes Economy access"); h.succeed();
    }
    @GameTest(template=EMPTY_STRUCTURE,batch="economy_integration")
    public void transfersRollbackRejectOverflowAndPersistBalances(GameTestHelper h) throws Exception {
        var from=dev.regnum.economy.TestPlayers.create(h); var to=dev.regnum.economy.TestPlayers.create(h);
        try (var operation=WalletPersistence.begin(from,to)) { CoinBalances.set(from,1000); CoinBalances.set(to,100); h.assertTrue(operation.commit(),"Initial balances commit durably"); }
        try (var operation=WalletPersistence.begin(from,to)) { CoinBalances.set(from,1); CoinBalances.set(to,1099); }
        h.assertTrue(CoinBalances.get(from)==1000&&CoinBalances.get(to)==100,"Uncommitted operation restores both wallets");
        h.assertTrue(CoinBalances.transfer(from,to,250)==CoinBalances.TransferResult.SUCCESS
                &&CoinBalances.get(from)==750&&CoinBalances.get(to)==350,"Successful transfer conserves copper");
        h.assertTrue(CoinBalances.transfer(from,to,751)==CoinBalances.TransferResult.INSUFFICIENT_FUNDS
                &&CoinBalances.transfer(from,from,1)==CoinBalances.TransferResult.SAME_PLAYER
                &&CoinBalances.get(from)==750&&CoinBalances.get(to)==350,"Rejected transfers preserve both balances");
        try (var operation=WalletPersistence.begin(to)) { CoinBalances.set(to,Long.MAX_VALUE); h.assertTrue(operation.commit(),"Maximum balance persists"); }
        h.assertTrue(CoinBalances.transfer(from,to,1)==CoinBalances.TransferResult.RECIPIENT_LIMIT&&CoinBalances.get(from)==750&&CoinBalances.get(to)==Long.MAX_VALUE,"Overflow cannot debit sender");
        var disk=h.getLevel().getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("playerdata").resolve(from.getStringUUID()+".dat");
        var saved=net.minecraft.nbt.NbtIo.readCompressed(disk,net.minecraft.nbt.NbtAccounter.unlimitedHeap());
        var restored=new net.minecraft.server.level.ServerPlayer(h.getLevel().getServer(),h.getLevel(),from.getGameProfile(),net.minecraft.server.level.ClientInformation.createDefault());
        // PlayerList caches advancements by UUID; the replacement must also have a listener.
        dev.regnum.economy.TestPlayers.connect(restored);
        h.assertTrue(restored.getAdvancements()==from.getAdvancements(),"Same-UUID reload uses the server’s cached advancement tracker");
        restored.load(saved); h.assertTrue(CoinBalances.get(restored)==750,"Committed player file restores the same wallet attachment"); h.succeed();
    }
    @GameTest(template=EMPTY_STRUCTURE,batch="economy_integration")
    public void conversionConservesValueAndFullInventoryFailurePreservesWallet(GameTestHelper h) throws Exception {
        var player=dev.regnum.economy.TestPlayers.create(h);
        player.containerMenu=WalletMenu.type().create(7,player.getInventory());
        player.getInventory().setItem(0,new ItemStack(Denomination.GOLD.item(),2));
        h.assertTrue(CoinConversion.deposit(player,0,false)==CoinConversion.Result.DEPOSITED
                &&CoinBalances.get(player)==20000&&player.getInventory().getItem(0).isEmpty(),"Deposit consumes physical coins for their exact value");
        h.assertTrue(CoinConversion.withdraw(player,101)==CoinConversion.Result.WITHDRAWN&&CoinBalances.get(player)==19899,"Withdrawal debits the exact delivered copper");
        for (int i=0;i<player.getInventory().items.size();i++) player.getInventory().setItem(i,new ItemStack(Items.STONE,64));
        var before=player.getInventory().save(new net.minecraft.nbt.ListTag());
        h.assertTrue(CoinConversion.withdraw(player,1)==CoinConversion.Result.SPACE&&CoinBalances.get(player)==19899
                &&before.equals(player.getInventory().save(new net.minecraft.nbt.ListTag())),"Full inventory rejects without changing money or items");
        player.containerMenu=player.inventoryMenu;
        h.assertTrue(CoinConversion.withdraw(player,1)==CoinConversion.Result.INVALID&&CoinBalances.get(player)==19899,"Conversion requires its authorized wallet menu"); h.succeed();
    }
}

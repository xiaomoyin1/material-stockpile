package cn.materialstockpile.client;

import cn.materialstockpile.net.Board;
import cn.materialstockpile.util.CollectDemand;
import cn.materialstockpile.util.ItemIds;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** 独立进程。仅用本地记录类型代替可选模组的请求类型，不启动外部收集器。 */
public final class VerifyRequests {
    public record Request(ItemStack stack, int count) {}
    private static void field(String name, Object value) throws Exception {
        var f = QuickCraftBridge.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(null, value);
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        field("requestConstructor", Request.class.getConstructor(ItemStack.class, int.class));
        field("stackGetter", Request.class.getMethod("stack"));
        field("countGetter", Request.class.getMethod("count"));
        Board b = new Board();
        for (var item : BuiltInRegistries.ITEM) {
            var holder = item.builtInRegistryHolder();
            if (!holder.areComponentsBound()) holder.bindComponents(net.minecraft.core.component.DataComponentMap.builder()
                    .set(net.minecraft.core.component.DataComponents.MAX_STACK_SIZE,64).build());
            if (item == Items.AIR || item == Items.STONE) continue;
            b.fillRows.add(new Board.Row(ItemIds.of(item), 8, 0, List.of(new Board.Claim("Alex", 2), new Board.Claim("Steve", 6))));
            if (b.fillRows.size() == 125) break;
        }
        var stone = Items.STONE.builtInRegistryHolder();
        if (!stone.areComponentsBound()) stone.bindComponents(net.minecraft.core.component.DataComponentMap.builder()
                .set(net.minecraft.core.component.DataComponents.MAX_STACK_SIZE,64).build());
        b.rows.add(new Board.Row("minecraft:stone", 17, 0, List.of(new Board.Claim("Alex", 3))));
        b.fillRows.add(new Board.Row("minecraft:stone", 8, 2, List.of(new Board.Claim("Alex", 6, 2))));
        var view = b.displayWithCarried("Alex", Map.of("minecraft:stone", 4));
        var target = CollectDemand.collectTargets(view, "Alex", true, true, true);
        if (target.size()!=126 || target.get("minecraft:stone")!=7) throw new AssertionError("reservation");
        List<Object> requests = new ArrayList<>();
        requests.add(new Request(new ItemStack(Items.STONE), 3));
        QuickCraftBridge.appendTargets(requests, view, target);
        if (requests.size()!=127 || ((Request)requests.getLast()).count()!=4) throw new AssertionError("append");
        for (int i=1; i<126; ++i) if (((Request)requests.get(i)).count()!=2) throw new AssertionError("share");
        QuickCraftBridge.appendTargets(requests, view, target);
        if (requests.size()!=127) throw new AssertionError("duplicate");
        System.out.println("[PASS] Request stub: 126 real items, personal shares, cross-page reservation, merge and repeat");
    }
}

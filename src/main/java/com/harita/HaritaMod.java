package com.harita;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraftforge.client.event.AddGuiOverlayLayersEvent;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;

import java.util.HashMap;
import java.util.Map;

@Mod("magaraharita")
public final class HaritaMod {
    private static final int SIZE = 96;
    private static final String[] MODES = {"Otomatik", "Yüzey", "Mağara"};

    private KeyMapping toggleKey, modeKey, bigKey;
    private boolean visible = true, big = false, warn = false, caveView = false;
    private int mode = 0, ticks = 0, budget = 0;
    private final int[] pixels = new int[SIZE * SIZE];
    private boolean ready = false;
    private KeyMapping.Category category;
    private ClientLevel lastLevel;
    // Sütun altında mağara var mı (önbellek)
    private final Map<Long, Boolean> caveCache = new HashMap<>();

    public HaritaMod(FMLJavaModLoadingContext context) {
        RegisterKeyMappingsEvent.BUS.addListener(this::registerKeys);
        ClientPlayerNetworkEvent.LoggingIn.BUS.addListener(this::loggedIn);
        TickEvent.ClientTickEvent.Post.BUS.addListener(this::onTick);
        AddGuiOverlayLayersEvent.BUS.addListener(this::addLayer);
    }

    private void registerKeys(RegisterKeyMappingsEvent event) {
        category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("magaraharita", "main"));
        toggleKey = key("Haritayı aç/kapat", InputConstants.KEY_M);
        modeKey = key("Harita modu değiştir", InputConstants.KEY_C);
        bigKey = key("Büyük harita", InputConstants.KEY_N);
        event.register(toggleKey);
        event.register(modeKey);
        event.register(bigKey);
    }

    private void loggedIn(ClientPlayerNetworkEvent.LoggingIn event) {
        warn = !Minecraft.getInstance().hasSingleplayerServer();
    }

    private void onTick(TickEvent.ClientTickEvent.Post event) {
        tick(Minecraft.getInstance());
    }

    private void addLayer(AddGuiOverlayLayersEvent event) {
        event.getLayeredDraw().add(Identifier.fromNamespaceAndPath("magaraharita", "harita"),
                (gfx, delta) -> render(gfx));
    }

    private KeyMapping key(String name, int code) {
        return new KeyMapping(name, InputConstants.Type.KEYBOARD, code, category);
    }

    private void tick(Minecraft mc) {
        if (mc.player == null || mc.level == null) return;

        if (warn && mc.gui.screen() == null) {
            warn = false;
            mc.gui.setScreen(new AlertScreen(
                    () -> mc.gui.setScreen(null),
                    Component.literal("§cDİKKAT!"),
                    Component.literal("BU MOD BAN YEMENİZE SEBEP OLABİLİR")));
        }

        while (toggleKey.consumeClick()) visible = !visible;
        while (bigKey.consumeClick()) big = !big;
        while (modeKey.consumeClick()) {
            mode = (mode + 1) % MODES.length;
            ticks = 0;
            mc.player.sendOverlayMessage(Component.literal("Harita: " + MODES[mode]));
        }

        if (mc.level != lastLevel) {
            lastLevel = mc.level;
            caveCache.clear();
            ticks = 0;
        }
        if (visible && ticks++ % 10 == 0) update(mc);
        if (ticks % 600 == 0) caveCache.clear();
    }

    private void update(Minecraft mc) {
        ClientLevel level = mc.level;
        BlockPos p = mc.player.blockPosition();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        boolean underground = level.dimensionType().hasCeiling()
                || (level.dimensionType().hasSkyLight()
                && level.getBrightness(LightLayer.SKY, p.above()) == 0);
        caveView = mode == 2 || (mode == 0 && underground);
        budget = 1200; // her güncellemede en fazla bu kadar yeni sütun taranır

        for (int px = 0; px < SIZE; px++) {
            for (int pz = 0; pz < SIZE; pz++) {
                int x = p.getX() + px - SIZE / 2;
                int z = p.getZ() + pz - SIZE / 2;
                int rgb = 0x101010;
                if (level.hasChunk(x >> 4, z >> 4)) {
                    rgb = caveView ? caveColor(level, pos, x, p.getY(), z)
                                   : surfaceColor(level, pos, x, z);
                }
                pixels[px * SIZE + pz] = 0xFF000000 | rgb;
            }
        }
        ready = true;
    }

    private int surfaceColor(ClientLevel level, BlockPos.MutableBlockPos pos, int x, int z) {
        int top = height(level, x, z) - 1;
        pos.set(x, top, z);
        BlockState state = level.getBlockState(pos);
        int color = state.getMapColor(level, pos).col;

        // Yükseklik gölgesi
        int north = height(level, x, z - 1) - 1;
        if (top > north) color = shade(color, 1.2f);
        else if (top < north) color = shade(color, 0.8f);

        // Altında mağara varsa mor nokta deseni
        if (((x | z) & 1) == 0 || caveCache.containsKey(key(x & ~1, z & ~1))) {
            if (hasCave(level, pos, x & ~1, z & ~1) && ((x + z) & 3) == 0) return 0xD040FF;
        }
        return color;
    }

    private boolean hasCave(ClientLevel level, BlockPos.MutableBlockPos pos, int x, int z) {
        long k = key(x, z);
        Boolean cached = caveCache.get(k);
        if (cached != null) return cached;
        if (budget <= 0 || !level.hasChunk(x >> 4, z >> 4)) return false;
        budget--;

        boolean found = false;
        int top = height(level, x, z) - 8;
        for (int y = top; y > level.getMinY(); y -= 2) {
            pos.set(x, y, z);
            if (level.getBlockState(pos).isAir()
                    && level.getBrightness(LightLayer.SKY, pos) == 0) {
                found = true;
                break;
            }
        }
        caveCache.put(k, found);
        return found;
    }

    private int caveColor(ClientLevel level, BlockPos.MutableBlockPos pos, int x, int py, int z) {
        for (int y = py + 2; y >= py - 8; y--) {
            pos.set(x, y, z);
            BlockState state = level.getBlockState(pos);
            FluidState fluid = state.getFluidState();
            if (fluid.is(FluidTags.LAVA)) return 0xFF6A00;
            if (fluid.is(FluidTags.WATER)) return 0x2060E0;
            if (!state.isAir()) continue;

            pos.set(x, y - 1, z);
            BlockState floor = level.getBlockState(pos);
            if (floor.isAir() || !floor.getFluidState().isEmpty()) continue;

            float light = Math.max(0.5f, Math.min(1.5f, 1f + (y - py) * 0.07f));
            return shade(0x9A9A9A, light);
        }
        return 0x202020; // kaya
    }

    private static int height(ClientLevel level, int x, int z) {
        return level.getHeightmapPos(Heightmap.Types.WORLD_SURFACE, new BlockPos(x, 0, z)).getY();
    }

    private void render(GuiGraphicsExtractor gfx) {
        Minecraft mc = Minecraft.getInstance();
        if (!visible || !ready || mc.player == null || mc.gui.hud.isHidden()) return;

        int size = big ? Math.min(gfx.guiWidth(), gfx.guiHeight()) - 40 : SIZE;
        int x = big ? (gfx.guiWidth() - size) / 2 : gfx.guiWidth() - size - 6;
        int y = big ? (gfx.guiHeight() - size) / 2 : 6;

        gfx.fill(x - 2, y - 2, x + size + 2, y + size + 2, 0xFF000000);
        // Aynı renkli komşu pikseller tek dikdörtgen olarak çizilir
        for (int px = 0; px < SIZE; px++) {
            int start = 0;
            for (int pz = 1; pz <= SIZE; pz++) {
                int color = pixels[px * SIZE + start];
                if (pz < SIZE && pixels[px * SIZE + pz] == color) continue;
                gfx.fill(x + px * size / SIZE, y + start * size / SIZE,
                        x + (px + 1) * size / SIZE, y + pz * size / SIZE, color);
                start = pz;
            }
        }

        // Oyuncu ve baktığı yön
        int cx = x + size / 2, cy = y + size / 2;
        double yaw = Math.toRadians(mc.player.getYRot());
        for (int i = 3; i <= 8; i += 2) {
            int dx = cx + (int) Math.round(-Math.sin(yaw) * i);
            int dy = cy + (int) Math.round(Math.cos(yaw) * i);
            gfx.fill(dx - 1, dy - 1, dx + 1, dy + 1, 0xFFFFFF00);
        }
        gfx.fill(cx - 2, cy - 2, cx + 2, cy + 2, 0xFFFF0000);

        BlockPos p = mc.player.blockPosition();
        String info = (caveView ? "Mağara" : "Yüzey") + "  " + p.getX() + " " + p.getY() + " " + p.getZ();
        gfx.text(mc.font, info, x + (size - mc.font.width(info)) / 2, y + size + 5, 0xFFFFFFFF, true);
    }

    private static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    private static int shade(int rgb, float f) {
        int r = Math.min(255, (int) (((rgb >> 16) & 255) * f));
        int g = Math.min(255, (int) (((rgb >> 8) & 255) * f));
        int b = Math.min(255, (int) ((rgb & 255) * f));
        return (r << 16) | (g << 8) | b;
    }
}

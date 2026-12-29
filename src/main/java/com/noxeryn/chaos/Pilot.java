package com.noxeryn.chaos;
import net.minecraft.world.item.component.SwingAnimation;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.Enemy;

/** Turns chat words into player actions. Mining and crafting are done by Baritone and Baritone+. */
public class Pilot implements ClientModInitializer {
    // each step of auto play: command, then the item that means it is finished
    private static final String[][] PLAN = {
            {"/craft wooden_pickaxe", "wooden_pickaxe"},
            {"/craft stone_pickaxe", "stone_pickaxe"},
            {"/craft iron_pickaxe", "iron_pickaxe"},
            {"/craft shield", "shield"},
    };

    private KeyMapping held;
    private int holdTicks, inventoryTicks, attackWait, step = -1, caveTicks;
    private boolean sent, searching, fighting;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft client) {
        if (client.player == null || client.level == null) return;
            client.options.pauseOnLostFocus = false;
        String word = ShortChaos.COMMANDS.poll();
        if (word != null) {
            System.out.println("[ShortChaos] got: " + word);
            if (client.gui.screen() instanceof InventoryScreen || client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) {
                client.gui.setScreen(null);
            }
            obey(client, word);
        }
        if (holdTicks > 0 && --holdTicks == 0) held.setDown(false);
        if (inventoryTicks > 0 && --inventoryTicks == 0 && client.gui.screen() instanceof InventoryScreen) {
            client.gui.setScreen(null);
        }
        if (fighting) fight(client);
        if (step >= 0) autoPlay(client);
        if (searching) lookForVillage(client);
    }

    private void obey(Minecraft client, String word) {
        switch (word) {
            case "امام" -> hold(client.options.keyUp);
            case "خلف" -> hold(client.options.keyDown);
            case "يمين" -> hold(client.options.keyRight);
            case "شمال" -> hold(client.options.keyLeft);
            case "انفنتوري" -> {
                client.gui.setScreen(new InventoryScreen(client.player));
                inventoryTicks = 60;
            }
            case "قاتل" -> {
                step = -1;
                searching = false;
                send(client, "#stop");
                chooseWeapon(client);
                fighting = true;
            }
            case "كل" -> eat(client);
            case "خشب" -> send(client, "#mine oak_log birch_log spruce_log");
            case "بيكاكس" -> send(client, "/craft wooden_pickaxe");
            case "ستون" -> send(client, "/craft stone_pickaxe");
            case "ايرون" -> send(client, "/craft iron_pickaxe");
            case "شيلد" -> send(client, "/craft shield");
            case "كهف" -> send(client, "#goto 30");
            case "قرية" -> {
                send(client, "#explore");
                searching = true;
            }
            case "العب" -> {
                step = 0;
                sent = false;
                searching = false;
            }
            default -> { // وقف
                step = -1;
                searching = false;
                if (fighting) stopFighting(client);
                send(client, "#stop");
                send(client, "/cancel");
            }
        }
    }

    private void hold(KeyMapping key) {
        if (held != null) held.setDown(false);
        held = key;
        held.setDown(true);
        holdTicks = 40; // two seconds
    }

    private void send(Minecraft client, String text) {
        if (text.startsWith("/")) client.player.connection.sendCommand(text.substring(1));
        else client.player.connection.sendChat(text);
    }

    // goes to the nearest monster it can see, until none are left within 24 blocks
    private void fight(Minecraft client) {
        if (client.gui.screen() != null) return;
        var player = client.player;
        Entity target = null;
        float best = 24f;
        for (Entity e : client.level.entitiesForRendering()) {
            String id = e.getType().getDescriptionId();
            // these two are calm until you hit them
            if (!(e instanceof Enemy) || !e.isAlive() || id.endsWith(".enderman") || id.endsWith(".zombified_piglin")) continue;
            float distance = player.distanceTo(e);
            if (distance < best && player.hasLineOfSight(e)) {
                best = distance;
                target = e;
            }
        }
        if (target == null) {
            stopFighting(client);
            return;
        }
        double dx = target.getX() - player.getX();
        double dz = target.getZ() - player.getZ();
        double dy = target.getY() + target.getBbHeight() * 0.7 - player.getEyeY();
        player.setYRot((float) Math.toDegrees(Math.atan2(-dx, dz)));
        player.setXRot((float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));

        if (attackWait > 0) attackWait--;
        // step back from a creeper after each hit so it does not explode
        boolean retreat = target.getType().getDescriptionId().endsWith(".creeper") && attackWait > 0 && best < 5f;
        client.options.keyUp.setDown(!retreat && best > 2.5f);
        client.options.keyDown.setDown(retreat);
        client.options.keyJump.setDown(player.horizontalCollision || player.isInWater());
        if (best < 3f && attackWait == 0) {
            client.gameMode.attack(player, target);
           player.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, true);
            attackWait = 13;
        }
    }

    private void stopFighting(Minecraft client) {
        fighting = false;
        client.options.keyUp.setDown(false);
        client.options.keyDown.setDown(false);
        client.options.keyJump.setDown(false);
    }

    private void chooseWeapon(Minecraft client) {
        var inventory = client.player.getInventory();
        for (String kind : new String[] {"_sword", "_axe"}) {
            for (int i = 0; i < 9; i++) {
                if (inventory.getItem(i).getItem().getDescriptionId().endsWith(kind)) {
                    inventory.setSelectedSlot(i);
                    return;
                }
            }
        }
    }

    private void eat(Minecraft client) {
        for (int i = 0; i < 9; i++) {
            if (client.player.getInventory().getItem(i).has(DataComponents.FOOD)) {
                client.player.getInventory().setSelectedSlot(i);
                hold(client.options.keyUse);
                return;
            }
        }
    }

    private boolean has(Minecraft client, String item) {
        var inventory = client.player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (inventory.getItem(i).getItem().getDescriptionId().endsWith("." + item)) return true;
        }
        return client.player.getOffhandItem().getItem().getDescriptionId().endsWith("." + item);
    }

    private void autoPlay(Minecraft client) {
        if (step < PLAN.length) {
            if (has(client, PLAN[step][1])) {
                step++;
                sent = false;
            } else if (!sent) {
                send(client, PLAN[step][0]);
                sent = true;
            }
        } else if (!sent) {
            send(client, "#goto 30"); // down to cave level
            caveTicks = 20 * 120;
            sent = true;
        } else if (--caveTicks <= 0) {
            step = -1;
            send(client, "#stop");
            send(client, "#explore");
            searching = true;
        }
    }

    private void lookForVillage(Minecraft client) {
        for (Entity e : client.level.entitiesForRendering()) {
            if (e.getType().getDescriptionId().endsWith(".villager")) {
                searching = false;
                send(client, "#stop");
                return;
            }
        }
    }
}

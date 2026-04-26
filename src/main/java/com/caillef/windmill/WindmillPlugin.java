package com.caillef.windmill;

import com.hypixel.hytale.component.*;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.EntityEventSystem;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.math.vector.Vector3i;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.RotationTuple;
import com.hypixel.hytale.server.core.command.system.CommandManager;
import com.hypixel.hytale.server.core.entity.movement.MovementStatesComponent;
import com.hypixel.hytale.server.core.event.events.BootEvent;
import com.hypixel.hytale.server.core.event.events.ecs.InteractivelyPickupItemEvent;
import com.hypixel.hytale.server.core.event.events.ecs.BreakBlockEvent;
import com.hypixel.hytale.server.core.event.events.ecs.PlaceBlockEvent;
import com.hypixel.hytale.server.core.event.events.ecs.UseBlockEvent;
import com.hypixel.hytale.server.core.event.events.player.PlayerChatEvent;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.inventory.container.EmptyItemContainer;
import com.hypixel.hytale.server.core.inventory.container.SimpleItemContainer;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.plugin.JavaPlugin;
import com.hypixel.hytale.server.core.plugin.JavaPluginInit;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

import javax.annotation.Nonnull;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;

public class WindmillPlugin extends JavaPlugin {

    private static WindmillPlugin instance;

    public WindmillPlugin(@Nonnull JavaPluginInit init) {
        super(init);
        instance = this;
        getLogger().at(Level.INFO).log("[WindmillPlugin] Plugin loaded!");
    }

    public static WindmillPlugin getInstance() {
        return instance;
    }

    // ─── Millstone data ──────────────────────────────────────────

    private static class MillstoneData {
        int wheatCount = 0;
        int flourCount = 0;
        long rotationStartMs = -1; // -1 = not rotating
        int wheatAtRotationStart = 0;
        int rotationSpeed = 4; // speed level: 1,2,4,8,16,32
    }

    private final Map<Long, MillstoneData> millstoneDataMap = new HashMap<>();

    private static long posKey(int x, int y, int z) {
        return ((long) x << 40) | ((long) (y & 0xFFFFF) << 20) | (z & 0xFFFFF);
    }

    private static long msPerWheat(int speed) {
        // speed 1=4s, 2=2s, 4=1s, 8=500ms, 16=250ms, 32=125ms
        return 4000L / speed;
    }

    private void computeMillstoneFlour(MillstoneData data) {
        if (data.rotationStartMs == -1) return;
        long elapsed = System.currentTimeMillis() - data.rotationStartMs;
        long msPerUnit = msPerWheat(data.rotationSpeed);
        int processed = (int) Math.min(elapsed / msPerUnit, data.wheatAtRotationStart);
        data.flourCount += processed;
        data.wheatCount -= processed;
        data.wheatAtRotationStart = data.wheatCount;
        data.rotationStartMs = System.currentTimeMillis();
    }

    private static boolean isMillstone(BlockType block) {
        return block != null && block.getId().contains("Millstone");
    }

    private static String millstoneStateIdFor(String dir, String speed) {
        return "*Millstone_State_Definitions_Turning" + dir + "_Horizontal" + speed;
    }

    private static int parseSpeed(String speed) {
        if (speed == null || speed.isEmpty()) return 4;
        try { return Integer.parseInt(speed); } catch (NumberFormatException e) { return 4; }
    }

    private void onMillstoneRotationStart(int x, int y, int z, int speed) {
        long key = posKey(x, y, z);
        MillstoneData data = millstoneDataMap.computeIfAbsent(key, k -> new MillstoneData());
        computeMillstoneFlour(data);
        data.rotationSpeed = speed;
        if (data.wheatCount > 0) {
            data.rotationStartMs = System.currentTimeMillis();
            data.wheatAtRotationStart = data.wheatCount;
        }
    }

    private void onMillstoneRotationStop(int x, int y, int z) {
        long key = posKey(x, y, z);
        MillstoneData data = millstoneDataMap.get(key);
        if (data != null) {
            computeMillstoneFlour(data);
            data.rotationStartMs = -1;
        }
    }

    // ─── Rotation axis enum & helpers ─────────────────────────────

    enum RotationAxis { Y, Z, X }

    private static RotationAxis rotationTupleToAxis(RotationTuple rot) {
        if (rot == null) return RotationAxis.Y;

        Rotation pitch = rot.pitch();
        Rotation yaw = rot.yaw();

        // Floor or ceiling → axis Y
        if (pitch == Rotation.None || pitch == Rotation.OneEighty) {
            return RotationAxis.Y;
        }
        // Wall placement (pitch == Ninety)
        if (pitch == Rotation.Ninety) {
            if (yaw == Rotation.None || yaw == Rotation.OneEighty) {
                return RotationAxis.Z;
            }
            if (yaw == Rotation.Ninety || yaw == Rotation.TwoSeventy) {
                return RotationAxis.X;
            }
        }
        return RotationAxis.Y; // fallback
    }

    private static RotationAxis getRotationAxis(World world, int x, int y, int z) {
        // First try to read axis from the block's state ID
        BlockType bt = world.getBlockType(new Vector3i(x, y, z));
        if (bt != null) {
            String id = bt.getId();
            if (id.contains("_VerticalNS")) return RotationAxis.Z;
            if (id.contains("_VerticalWE")) return RotationAxis.X;
            if (id.contains("_Horizontal")) return RotationAxis.Y;
        }
        // Fallback to chunk rotation (for freshly placed blocks not yet state-set)
        long chunkKey = ChunkUtil.indexChunkFromBlock(x, z);
        var chunk = world.getChunkIfLoaded(chunkKey);
        if (chunk == null) return RotationAxis.Y;
        RotationTuple rot = RotationTuple.get(chunk.getRotationIndex(x, y, z));
        return rotationTupleToAxis(rot);
    }

    // Gear offsets: neighbors in the plane of rotation (for small gear ↔ small gear)
    private static int[][] getGearOffsets(RotationAxis axis) {
        return switch (axis) {
            case Y -> new int[][]{{1,0,0}, {-1,0,0}, {0,0,1}, {0,0,-1}};
            case Z -> new int[][]{{1,0,0}, {-1,0,0}, {0,1,0}, {0,-1,0}};
            case X -> new int[][]{{0,1,0}, {0,-1,0}, {0,0,1}, {0,0,-1}};
        };
    }

    // Shaft offsets: perpendicular to the plane of rotation (for axis blocks)
    private static int[][] getShaftOffsets(RotationAxis axis) {
        return switch (axis) {
            case Y -> new int[][]{{0,1,0}, {0,-1,0}};
            case Z -> new int[][]{{0,0,1}, {0,0,-1}};
            case X -> new int[][]{{1,0,0}, {-1,0,0}};
        };
    }

    // All 12 diagonals across all 3 planes (for cross-axis BigGear connections)
    private static final int[][] ALL_DIAGONALS = {
        // Plan XZ (axis Y)
        {1,0,1}, {1,0,-1}, {-1,0,1}, {-1,0,-1},
        // Plan XY (axis Z)
        {1,1,0}, {1,-1,0}, {-1,1,0}, {-1,-1,0},
        // Plan YZ (axis X)
        {0,1,1}, {0,1,-1}, {0,-1,1}, {0,-1,-1}
    };

    // Check if a diagonal offset is in the plane of a given axis
    private static boolean isInPlane(int[] offset, RotationAxis axis) {
        return switch (axis) {
            case Y -> offset[1] == 0;
            case Z -> offset[2] == 0;
            case X -> offset[0] == 0;
        };
    }

    // Check if a diagonal connection is valid between two blocks (BigGear ↔ SmallSizeGear)
    private static boolean isDiagValid(int[] offset, RotationAxis selfAxis, RotationAxis nbAxis) {
        if (selfAxis == nbAxis) {
            // Same axis: offset must be in the shared plane
            return isInPlane(offset, selfAxis);
        }
        // Cross-axis (BigGear ↔ SmallSizeGear): offset must be in BOTH planes
        return isInPlane(offset, selfAxis) && isInPlane(offset, nbAxis);
    }

    // Check if a diagonal connection is valid between two BigGears on different axes
    // Offset must be ±1 along both axes, 0 along the third
    private static boolean isBigBigDiagValid(int[] offset, RotationAxis axisA, RotationAxis axisB) {
        if (axisA == axisB) return false;
        boolean alongA = switch (axisA) {
            case Y -> offset[1] != 0;
            case Z -> offset[2] != 0;
            case X -> offset[0] != 0;
        };
        boolean alongB = switch (axisB) {
            case Y -> offset[1] != 0;
            case Z -> offset[2] != 0;
            case X -> offset[0] != 0;
        };
        int nonZero = (offset[0] != 0 ? 1 : 0) + (offset[1] != 0 ? 1 : 0) + (offset[2] != 0 ? 1 : 0);
        return alongA && alongB && nonZero == 2;
    }

    // For cross-axis BigGear↔BigGear: determine if gears should turn the same direction.
    // Product of offset components along each gear's axis: positive = same, negative = opposite.
    private static boolean crossAxisSameDir(int[] offset, RotationAxis axisA, RotationAxis axisB) {
        int compA = switch (axisA) {
            case Y -> offset[1];
            case Z -> offset[2];
            case X -> offset[0];
        };
        int compB = switch (axisB) {
            case Y -> offset[1];
            case Z -> offset[2];
            case X -> offset[0];
        };
        return compA * compB > 0;
    }

    // Get the expected neighbor direction based on connection type.
    // Same-axis gears and BigSmall always opposite.
    // Cross-axis BigBig depends on diagonal position.
    private static String neighborDir(String selfDir, boolean bigBig, int[] offset, RotationAxis selfAxis, RotationAxis nbAxis) {
        if (bigBig && crossAxisSameDir(offset, selfAxis, nbAxis)) {
            return selfDir;
        }
        return opposite(selfDir);
    }

    // ─── ECS Handlers ─────────────────────────────────────────────

    private class PlaceBlockSystem extends EntityEventSystem<EntityStore, PlaceBlockEvent> {
        public PlaceBlockSystem() {
            super(PlaceBlockEvent.class);
        }

        @Override
        public void handle(int index, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store, CommandBuffer<EntityStore> commandBuffer, PlaceBlockEvent event) {
            String blockId = event.getItemInHand().getItemId();
            Vector3i position = event.getTargetBlock();
            RotationTuple eventRot = event.getRotation();
            // Capture rotation NOW — may not be in chunk yet when world.execute runs
            RotationAxis placedAxis = rotationTupleToAxis(eventRot);

            getLogger().at(Level.INFO).log("[PLACE] block=%s pos=%s rotation=%s axis=%s",
                blockId, position, eventRot, placedAxis);

            Universe universe = Universe.get();
            PlayerRef player = universe.getPlayers().getFirst();
            assert player != null;
            assert player.getWorldUuid() != null;
            World world = Universe.get().getWorld(player.getWorldUuid());
            assert world != null;

            if (blockId.contains("Gear") || blockId.contains("Axis") || blockId.contains("Windmill") || blockId.contains("Millstone")) {
                world.execute(() -> {
                    // Block placement adjacent to BigWoodenGear — prevent it
                    // Check all 3 planes for BigGear neighbors
                    for (int[][] offsets : new int[][][]{
                        getGearOffsets(RotationAxis.Y),
                        getGearOffsets(RotationAxis.Z),
                        getGearOffsets(RotationAxis.X)
                    }) {
                        for (int[] o : offsets) {
                            BlockType nb = world.getBlockType(new Vector3i(position.x + o[0], position.y + o[1], position.z + o[2]));
                            if (isBigGear(nb)) {
                                RotationAxis bigAxis = getRotationAxis(world, position.x + o[0], position.y + o[1], position.z + o[2]);
                                // Only block if the offset is in the BigGear's plane (not along its shaft)
                                if (isInPlane(o, bigAxis)) {
                                    world.breakBlock(position.x, position.y, position.z, 0);
                                    return;
                                }
                            }
                        }
                    }

                    propagateFromBlock(world, position.x, position.y, position.z, placedAxis);
                });
            }
        }

        @Override
        public Query<EntityStore> getQuery() {
            return Archetype.empty();
        }
    }

    private class UseBlockSystem extends EntityEventSystem<EntityStore, UseBlockEvent.Pre> {
        public UseBlockSystem() {
            super(UseBlockEvent.Pre.class);
        }

        @Override
        public void handle(int index, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store, CommandBuffer<EntityStore> commandBuffer, UseBlockEvent.Pre event) {
            getLogger().at(Level.INFO).log("used %s at %s", event.getBlockType().toString(), event.getTargetBlock().toString());

            BlockType blockType = event.getBlockType();

            // Millstone interaction
            if (blockType != null && blockType.getId().contains("Millstone")) {
                Vector3i position = event.getTargetBlock();
                Universe universe = Universe.get();
                PlayerRef player = universe.getPlayers().getFirst();
                World world = Universe.get().getWorld(player.getWorldUuid());
                if (world == null) return;

                var context = event.getContext();
                var heldItem = context.getHeldItem();
                getLogger().at(Level.INFO).log("[MILLSTONE] UseBlock! heldItem=%s itemId=%s",
                    heldItem != null ? heldItem.toString() : "null",
                    heldItem != null ? heldItem.getItemId() : "none");

                // Cancel default interaction (prevents placing wheat as a block)
                event.setCancelled(true);

                // ECS context for inventory operations (valid only in handler scope)
                Ref<EntityStore> entityRef = player.getReference();
                var combined = InventoryComponent.getCombined(store, entityRef, InventoryComponent.HOTBAR_STORAGE_BACKPACK);

                long key = posKey(position.x, position.y, position.z);
                MillstoneData data = millstoneDataMap.computeIfAbsent(key, k -> new MillstoneData());
                computeMillstoneFlour(data);

                if (heldItem != null && heldItem.getItemId().contains("Wheat")) {
                    // Sneak = add all wheat, normal = add 1
                    var movComp = store.getComponent(entityRef, MovementStatesComponent.getComponentType());
                    boolean isCrouching = movComp != null && movComp.getMovementStates().crouching;
                    int qty = isCrouching ? heldItem.getQuantity() : 1;
                    data.wheatCount += qty;
                    combined.removeItemStack(new ItemStack("Plant_Crop_Wheat_Item", qty));
                    boolean isCurrentlyRotating = blockType.getId().contains("Turning");
                    if (isCurrentlyRotating) {
                        data.rotationSpeed = parseSpeed(getSpeed(blockType));
                        data.rotationStartMs = System.currentTimeMillis();
                        data.wheatAtRotationStart = data.wheatCount;
                    }
                    getLogger().at(Level.INFO).log("[MILLSTONE] Added %d wheat at %s, total=%d rotating=%b crouching=%b", qty, position, data.wheatCount, isCurrentlyRotating, isCrouching);
                } else {
                    // Drop flour or wheat on the ground (deferred to avoid Store lock)
                    if (data.flourCount > 0) {
                        int amount = data.flourCount;
                        data.flourCount = 0;
                        world.execute(() -> {
                            SimpleItemContainer.addOrDropItemStack(store, entityRef, EmptyItemContainer.INSTANCE, new ItemStack("Ingredient_Flour", amount));
                        });
                        getLogger().at(Level.INFO).log("[MILLSTONE] Dropped %d flour at %s", amount, position);
                    } else if (data.wheatCount > 0) {
                        int amount = data.wheatCount;
                        data.wheatCount = 0;
                        data.wheatAtRotationStart = 0;
                        world.execute(() -> {
                            SimpleItemContainer.addOrDropItemStack(store, entityRef, EmptyItemContainer.INSTANCE, new ItemStack("Plant_Crop_Wheat_Item", amount));
                        });
                        getLogger().at(Level.INFO).log("[MILLSTONE] Dropped %d wheat back at %s", amount, position);
                    }
                }
                return;
            }

            if (blockType != null && blockType.getId().contains("MagicGear")) {
                Vector3i position = event.getTargetBlock();
                Universe universe = Universe.get();
                PlayerRef player = universe.getPlayers().getFirst();
                World world = Universe.get().getWorld(player.getWorldUuid());
                if (world == null) return;

                world.execute(() -> {
                    BlockType updated = world.getBlockType(new Vector3i(position.x, position.y, position.z));
                    if (updated == null) return;
                    String dir = getDirection(updated);
                    String speed = getSpeed(updated);
                    if (dir != null) {
                        propagateWithSpeed(world, position.x, position.y, position.z, dir, speed, new HashSet<>());
                    }
                });
            }
        }

        @Override
        public Query<EntityStore> getQuery() {
            return Archetype.empty();
        }
    }

    private class BreakBlockSystem extends EntityEventSystem<EntityStore, BreakBlockEvent> {
        public BreakBlockSystem() {
            super(BreakBlockEvent.class);
        }

        @Override
        public void handle(int index, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store, CommandBuffer<EntityStore> commandBuffer, BreakBlockEvent event) {
            BlockType blockType = event.getBlockType();
            if (blockType == null || (!blockType.getId().contains("Gear") && !blockType.getId().contains("Axis") && !blockType.getId().contains("Windmill") && !blockType.getId().contains("Millstone"))) return;

            Vector3i position = event.getTargetBlock();
            Universe universe = Universe.get();
            PlayerRef player = universe.getPlayers().getFirst();
            World world = Universe.get().getWorld(player.getWorldUuid());
            if (world == null) return;

            // Millstone broken: drop stored items on the ground (deferred)
            if (blockType.getId().contains("Millstone")) {
                Ref<EntityStore> entityRef = player.getReference();
                long key = posKey(position.x, position.y, position.z);
                MillstoneData data = millstoneDataMap.remove(key);
                if (data != null) {
                    computeMillstoneFlour(data);
                    int flour = data.flourCount;
                    int wheat = data.wheatCount;
                    world.execute(() -> {
                        if (flour > 0) {
                            SimpleItemContainer.addOrDropItemStack(store, entityRef, EmptyItemContainer.INSTANCE, new ItemStack("Ingredient_Flour", flour));
                        }
                        if (wheat > 0) {
                            SimpleItemContainer.addOrDropItemStack(store, entityRef, EmptyItemContainer.INSTANCE, new ItemStack("Plant_Crop_Wheat_Item", wheat));
                        }
                    });
                }
                return;
            }

            boolean brokenWasSmallSizeGear = isSmallSizeGear(blockType);
            boolean brokenWasBigGear = isBigGear(blockType);
            boolean brokenWasGear = isGear(blockType);
            boolean brokenWasAxis = isAxis(blockType);

            // Read the axis BEFORE the block is destroyed
            RotationAxis brokenAxis = getRotationAxis(world, position.x, position.y, position.z);

            world.execute(() -> {
                // Gear offsets (in-plane neighbors)
                if (brokenWasGear && !brokenWasBigGear) {
                    for (int[] o : getGearOffsets(brokenAxis)) {
                        recalcNeighbor(world, position.x + o[0], position.y + o[1], position.z + o[2]);
                    }
                }

                // Diagonal neighbors (BigGear ↔ SmallSizeGear or BigGear ↔ BigGear cross-axis)
                if (brokenWasBigGear || brokenWasSmallSizeGear) {
                    for (int[] o : ALL_DIAGONALS) {
                        int nx = position.x + o[0], ny = position.y + o[1], nz = position.z + o[2];
                        BlockType nb = world.getBlockType(new Vector3i(nx, ny, nz));
                        if (nb == null) continue;
                        boolean bigSmall = (brokenWasBigGear && isSmallSizeGear(nb)) || (brokenWasSmallSizeGear && isBigGear(nb));
                        boolean bigBig = brokenWasBigGear && isBigGear(nb);
                        if (!bigSmall && !bigBig) continue;
                        RotationAxis nbAxis = getRotationAxis(world, nx, ny, nz);
                        if (bigBig && !isBigBigDiagValid(o, brokenAxis, nbAxis)) continue;
                        if (bigSmall && !isDiagValid(o, brokenAxis, nbAxis)) continue;
                        recalcNeighbor(world, nx, ny, nz);
                    }
                }

                // Shaft neighbors (perpendicular to plane)
                if (brokenWasAxis || brokenWasGear) {
                    for (int[] o : getShaftOffsets(brokenAxis)) {
                        int nx = position.x + o[0], ny = position.y + o[1], nz = position.z + o[2];
                        BlockType nb = world.getBlockType(new Vector3i(nx, ny, nz));
                        if (isRotatable(nb)) {
                            recalcNeighbor(world, nx, ny, nz);
                        }
                    }
                }
            });
        }

        @Override
        public Query<EntityStore> getQuery() {
            return Archetype.empty();
        }
    }

    private class InteractivelyPickupItemSystem extends EntityEventSystem<EntityStore, InteractivelyPickupItemEvent> {
        public InteractivelyPickupItemSystem() {
            super(InteractivelyPickupItemEvent.class);
        }

        @Override
        public void handle(int index, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store, CommandBuffer<EntityStore> commandBuffer, InteractivelyPickupItemEvent event) {
            getLogger().at(Level.INFO).log("used %s at %s", event.getItemStack().getItem().toString());
        }

        @Override
        public Query<EntityStore> getQuery() {
            return Archetype.empty();
        }
    }

    // ─── Block type helpers ───────────────────────────────────────

    private static boolean isRotatable(BlockType block) {
        if (block == null) return false;
        String id = block.getId();
        return id.contains("Gear") || id.contains("Axis") || id.contains("Windmill") || id.contains("Millstone");
    }

    private static boolean isGear(BlockType block) {
        return block != null && (block.getId().contains("Gear") || block.getId().contains("Windmill"));
    }

    private static boolean isSmallGear(BlockType block) {
        return block != null && block.getId().contains("WoodenGear") && !block.getId().contains("Big");
    }

    private static boolean isBigGear(BlockType block) {
        return block != null && block.getId().contains("BigWoodenGear");
    }

    private static boolean isAxis(BlockType block) {
        return block != null && block.getId().contains("Axis");
    }

    private static boolean isMotor(BlockType block) {
        return block != null && (block.getId().contains("MagicGear") || block.getId().contains("Windmill"));
    }

    // SmallGear OR MagicGear — same physical size, both connect diagonally with BigGear
    private static boolean isSmallSizeGear(BlockType block) {
        return isSmallGear(block) || isMotor(block);
    }

    private static String getDirection(BlockType block) {
        String id = block.getId();
        if (id.contains("TurningRight") || id.contains("Turning_Right")) return "Right";
        if (id.contains("TurningLeft") || id.contains("Turning_Left")) return "Left";
        if (id.contains("MagicGear") && !id.contains("Turning")) return "Right";
        if (id.contains("Windmill") && !id.contains("Turning")) return "Right";
        return null;
    }

    private static String opposite(String dir) {
        return dir.equals("Right") ? "Left" : "Right";
    }

    private static String getSpeed(BlockType block) {
        String id = block.getId();
        // Extract trailing digits from the state ID
        int i = id.length() - 1;
        while (i >= 0 && Character.isDigit(id.charAt(i))) i--;
        String trailing = id.substring(i + 1);
        if (!trailing.isEmpty()) {
            return switch (trailing) {
                case "1", "2", "4", "8", "16", "32" -> trailing;
                default -> "";
            };
        }
        // MagicGear in base state (no state suffix) defaults to speed 2
        if (isMotor(block)) return "2";
        return "";
    }

    private static String orientationSuffix(RotationAxis axis) {
        return switch (axis) {
            case Y -> "_Horizontal";
            case Z -> "_VerticalNS";
            case X -> "_VerticalWE";
        };
    }

    private static String halfSpeed(String speed) {
        if (speed.isEmpty()) speed = "4";
        return switch (speed) {
            case "32" -> "16";
            case "16" -> "8";
            case "8" -> "4";
            case "4" -> "2";
            case "2" -> "1";
            case "1" -> null;
            default -> null;
        };
    }

    private static String doubleSpeed(String speed) {
        if (speed.isEmpty()) speed = "4";
        return switch (speed) {
            case "1" -> "2";
            case "2" -> "4";
            case "4" -> "8";
            case "8" -> "16";
            case "16" -> "32";
            case "32" -> null;
            default -> null;
        };
    }

    private static String stateIdFor(BlockType block, String dir, String speed, RotationAxis axis) {
        String prefix;
        if (block.getId().contains("Millstone")) {
            prefix = "*Millstone_State_Definitions_Turning";
        } else if (block.getId().contains("Axis")) {
            prefix = "*Axis_State_Definitions_Turning";
        } else if (block.getId().contains("BigWoodenGear")) {
            prefix = "*BigWoodenGear_State_Definitions_Turning";
        } else {
            prefix = "*WoodenGear_State_Definitions_Turning";
        }
        return prefix + dir + orientationSuffix(axis) + speed;
    }

    private static String staticStateIdFor(BlockType block, RotationAxis axis) {
        String prefix;
        if (block.getId().contains("Millstone")) {
            prefix = "*Millstone_State_Definitions_Static";
        } else if (block.getId().contains("Axis")) {
            prefix = "*Axis_State_Definitions_Static";
        } else if (block.getId().contains("BigWoodenGear")) {
            prefix = "*BigWoodenGear_State_Definitions_Static";
        } else {
            prefix = "*WoodenGear_State_Definitions_Static";
        }
        return prefix + orientationSuffix(axis);
    }

    private void setBlockKeepRotation(World world, int x, int y, int z, String stateId) {
        world.setBlock(x, y, z, "Empty");
        world.setBlock(x, y, z, stateId);
    }

    // ─── Propagation logic (3D-aware) ─────────────────────────────

    private void propagateFromBlock(World world, int x, int y, int z) {
        propagateFromBlock(world, x, y, z, null);
    }

    private void propagateFromBlock(World world, int x, int y, int z, RotationAxis knownAxis) {
        BlockType self = world.getBlockType(new Vector3i(x, y, z));
        if (!isRotatable(self)) {
            getLogger().at(Level.INFO).log("[PROPAGATE] %d,%d,%d not rotatable (type=%s)", x, y, z, self != null ? self.getId() : "null");
            return;
        }

        // Millstone: terminal block, only check the block above
        if (isMillstone(self)) {
            BlockType above = world.getBlockType(new Vector3i(x, y + 1, z));
            if (above != null && isRotatable(above)) {
                RotationAxis aboveAxis = getRotationAxis(world, x, y + 1, z);
                if (aboveAxis == RotationAxis.Y) {
                    String aboveDir = getDirection(above);
                    String aboveSpeed = getSpeed(above);
                    if (aboveDir != null) {
                        setBlockKeepRotation(world, x, y, z, millstoneStateIdFor(aboveDir, aboveSpeed));
                        onMillstoneRotationStart(x, y, z, parseSpeed(aboveSpeed));
                    }
                }
            }
            return; // Millstone never propagates
        }

        // Use known axis (from PlaceBlockEvent) or read from chunk
        RotationAxis selfAxis = knownAxis != null ? knownAxis : getRotationAxis(world, x, y, z);
        RotationAxis chunkAxis = getRotationAxis(world, x, y, z);

        String selfDir = getDirection(self);
        String speed = getSpeed(self);

        getLogger().at(Level.INFO).log("[PROPAGATE] %d,%d,%d type=%s knownAxis=%s chunkAxis=%s selfDir=%s speed=%s",
            x, y, z, self.getId(), knownAxis, chunkAxis, selfDir, speed);

        if (selfDir == null) {
            selfDir = findDirectionFromNeighbors(world, x, y, z, self, selfAxis);
            getLogger().at(Level.INFO).log("[PROPAGATE] findDirection result=%s", selfDir);
            if (selfDir == null) return;
            if (selfDir.equals("CONFLICT")) {
                getLogger().at(Level.INFO).log("Gear conflict at %d %d %d – destroying block", x, y, z);
                world.breakBlock(x, y, z, 0);
                return;
            }

            speed = findSpeedFromNeighbors(world, x, y, z, self, selfAxis);
            if (speed == null) {
                getLogger().at(Level.INFO).log("Speed limit at %d %d %d – destroying block", x, y, z);
                world.breakBlock(x, y, z, 0);
                return;
            }

            if (!isMotor(self)) {
                String stateId = stateIdFor(self, selfDir, speed, selfAxis);
                getLogger().at(Level.INFO).log("[PROPAGATE] Setting state: %s (speed from neighbors: %s)", stateId, speed);
                setBlockKeepRotation(world, x, y, z, stateId);
                propagateWithSpeed(world, x, y, z, selfDir, speed, new HashSet<>());
                return;
            }
        } else {
            if (hasConflict(world, x, y, z, self, selfDir)) {
                getLogger().at(Level.INFO).log("Gear conflict at %d %d %d – destroying block", x, y, z);
                world.breakBlock(x, y, z, 0);
                return;
            }
        }

        propagateWithSpeed(world, x, y, z, selfDir, speed, new HashSet<>());
    }

    private String findDirectionFromNeighbors(World world, int x, int y, int z, BlockType self, RotationAxis selfAxis) {
        String result = null;

        getLogger().at(Level.INFO).log("[FIND_DIR] selfAxis=%s isGear=%b isBigGear=%b isMotor=%b",
            selfAxis, isGear(self), isBigGear(self), isMotor(self));

        // Small gears connect in-plane to other small gears — opposite direction, same axis
        if (isGear(self) && !isBigGear(self)) {
            for (int[] o : getGearOffsets(selfAxis)) {
                BlockType nb = world.getBlockType(new Vector3i(x + o[0], y + o[1], z + o[2]));
                if (isGear(nb) && !isBigGear(nb)) {
                    RotationAxis nbAxis = getRotationAxis(world, x + o[0], y + o[1], z + o[2]);
                    if (nbAxis != selfAxis) continue; // must be same axis
                    String nbDir = getDirection(nb);
                    if (nbDir != null) {
                        String required = opposite(nbDir);
                        if (result != null && !result.equals(required)) return "CONFLICT";
                        result = required;
                    }
                }
            }
        }

        // Diagonal: BigGear ↔ SmallSizeGear or BigGear ↔ BigGear cross-axis — opposite direction
        if (isBigGear(self) || isSmallSizeGear(self)) {
            for (int[] o : ALL_DIAGONALS) {
                BlockType nb = world.getBlockType(new Vector3i(x + o[0], y + o[1], z + o[2]));
                if (nb == null) continue;
                boolean bigSmall = (isBigGear(self) && isSmallSizeGear(nb)) || (isSmallSizeGear(self) && isBigGear(nb));
                boolean bigBig = isBigGear(self) && isBigGear(nb);
                if (!bigSmall && !bigBig) continue;
                RotationAxis nbAxis = getRotationAxis(world, x + o[0], y + o[1], z + o[2]);
                if (bigBig && !isBigBigDiagValid(o, selfAxis, nbAxis)) continue;
                if (bigSmall && !isDiagValid(o, selfAxis, nbAxis)) continue;
                if (bigSmall && selfAxis != nbAxis && !isBigGear(self) && !isBigGear(nb)) continue;
                String nbDir = getDirection(nb);
                if (nbDir != null) {
                    // Cross-axis BigBig: direction depends on diagonal position
                    String required = bigBig && crossAxisSameDir(o, selfAxis, nbAxis) ? nbDir : opposite(nbDir);
                    if (result != null && !result.equals(required)) return "CONFLICT";
                    result = required;
                }
            }
        }

        // Shaft neighbors — same direction, same axis
        for (int[] o : getShaftOffsets(selfAxis)) {
            BlockType nb = world.getBlockType(new Vector3i(x + o[0], y + o[1], z + o[2]));
            if (!isRotatable(nb)) continue;
            RotationAxis nbAxis = getRotationAxis(world, x + o[0], y + o[1], z + o[2]);
            if (nbAxis != selfAxis) continue;
            String nbDir = getDirection(nb);
            if (nbDir != null) {
                if (result != null && !result.equals(nbDir)) return "CONFLICT";
                result = nbDir;
            }
        }

        return result;
    }

    private String findSpeedFromNeighbors(World world, int x, int y, int z, BlockType self, RotationAxis selfAxis) {

        // Small gears check in-plane neighbors
        if (isGear(self) && !isBigGear(self)) {
            for (int[] o : getGearOffsets(selfAxis)) {
                BlockType nb = world.getBlockType(new Vector3i(x + o[0], y + o[1], z + o[2]));
                if (isGear(nb) && !isBigGear(nb) && getDirection(nb) != null) {
                    RotationAxis nbAxis = getRotationAxis(world, x + o[0], y + o[1], z + o[2]);
                    if (nbAxis != selfAxis) continue;
                    return getSpeed(nb);
                }
            }
        }

        // Diagonal: BigGear ↔ SmallSizeGear (speed halves/doubles) or BigGear ↔ BigGear cross-axis (same speed)
        if (isBigGear(self) || isSmallSizeGear(self)) {
            for (int[] o : ALL_DIAGONALS) {
                BlockType nb = world.getBlockType(new Vector3i(x + o[0], y + o[1], z + o[2]));
                if (nb == null || getDirection(nb) == null) continue;
                RotationAxis nbAxis = getRotationAxis(world, x + o[0], y + o[1], z + o[2]);
                boolean bigSmall = (isBigGear(self) && isSmallSizeGear(nb)) || (isSmallSizeGear(self) && isBigGear(nb));
                boolean bigBig = isBigGear(self) && isBigGear(nb);
                if (!bigSmall && !bigBig) continue;
                if (bigBig && !isBigBigDiagValid(o, selfAxis, nbAxis)) continue;
                if (bigSmall && !isDiagValid(o, selfAxis, nbAxis)) continue;
                if (bigSmall && selfAxis != nbAxis && !isBigGear(self) && !isBigGear(nb)) continue;
                if (bigBig) {
                    return getSpeed(nb);
                }
                if (isBigGear(self) && isSmallSizeGear(nb)) {
                    return halfSpeed(getSpeed(nb));
                }
                if (isSmallSizeGear(self) && isBigGear(nb)) {
                    return doubleSpeed(getSpeed(nb));
                }
            }
        }

        // Shaft neighbors
        for (int[] o : getShaftOffsets(selfAxis)) {
            BlockType nb = world.getBlockType(new Vector3i(x + o[0], y + o[1], z + o[2]));
            if (isRotatable(nb) && getDirection(nb) != null) {
                RotationAxis nbAxis = getRotationAxis(world, x + o[0], y + o[1], z + o[2]);
                if (nbAxis != selfAxis) continue;
                return getSpeed(nb);
            }
        }
        return "";
    }

    private boolean hasConflict(World world, int x, int y, int z, BlockType self, String selfDir) {
        RotationAxis selfAxis = getRotationAxis(world, x, y, z);

        // In-plane: small gear ↔ small gear → must be opposite (same = conflict)
        if (isGear(self) && !isBigGear(self)) {
            for (int[] o : getGearOffsets(selfAxis)) {
                BlockType nb = world.getBlockType(new Vector3i(x + o[0], y + o[1], z + o[2]));
                if (isGear(nb) && !isBigGear(nb)) {
                    RotationAxis nbAxis = getRotationAxis(world, x + o[0], y + o[1], z + o[2]);
                    if (nbAxis != selfAxis) continue;
                    String nbDir = getDirection(nb);
                    if (nbDir != null && nbDir.equals(selfDir)) return true;
                }
            }
        }

        // Diagonal: BigGear ↔ SmallSizeGear or BigGear ↔ BigGear cross-axis → must be opposite (same = conflict)
        if (isBigGear(self) || isSmallSizeGear(self)) {
            for (int[] o : ALL_DIAGONALS) {
                BlockType nb = world.getBlockType(new Vector3i(x + o[0], y + o[1], z + o[2]));
                if (nb == null) continue;
                boolean bigSmall = (isBigGear(self) && isSmallSizeGear(nb)) || (isSmallSizeGear(self) && isBigGear(nb));
                boolean bigBig = isBigGear(self) && isBigGear(nb);
                if (!bigSmall && !bigBig) continue;
                RotationAxis nbAxis = getRotationAxis(world, x + o[0], y + o[1], z + o[2]);
                if (bigBig && !isBigBigDiagValid(o, selfAxis, nbAxis)) continue;
                if (bigSmall && !isDiagValid(o, selfAxis, nbAxis)) continue;
                if (bigSmall && selfAxis != nbAxis && !isBigGear(self) && !isBigGear(nb)) continue;
                String nbDir = getDirection(nb);
                if (nbDir != null) {
                    // Cross-axis BigBig: expected direction depends on diagonal
                    String expectedNb = neighborDir(selfDir, bigBig, o, selfAxis, nbAxis);
                    if (!nbDir.equals(expectedNb)) return true;
                }
            }
        }

        // Shaft: must be same direction (different = conflict)
        for (int[] o : getShaftOffsets(selfAxis)) {
            BlockType nb = world.getBlockType(new Vector3i(x + o[0], y + o[1], z + o[2]));
            if (!isRotatable(nb)) continue;
            RotationAxis nbAxis = getRotationAxis(world, x + o[0], y + o[1], z + o[2]);
            if (nbAxis != selfAxis) continue;
            String nbDir = getDirection(nb);
            if (nbDir != null && !nbDir.equals(selfDir)) return true;
        }
        return false;
    }

    private void propagateWithSpeed(World world, int x, int y, int z, String dir, String speed, Set<Long> visited) {
        long key = ((long) x << 40) | ((long) (y & 0xFFFFF) << 20) | (z & 0xFFFFF);
        if (!visited.add(key)) return;

        BlockType self = world.getBlockType(new Vector3i(x, y, z));
        if (isMillstone(self)) return;
        RotationAxis selfAxis = getRotationAxis(world, x, y, z);

        // In-plane: small gear ↔ small gear → opposite dir, same speed, same axis
        if (isGear(self) && !isBigGear(self)) {
            for (int[] o : getGearOffsets(selfAxis)) {
                int nx = x + o[0], ny = y + o[1], nz = z + o[2];
                BlockType nb = world.getBlockType(new Vector3i(nx, ny, nz));
                if (!isGear(nb) || isBigGear(nb) || isMotor(nb)) continue;
                RotationAxis nbAxis = getRotationAxis(world, nx, ny, nz);
                if (nbAxis != selfAxis) continue;
                setBlockKeepRotation(world, nx, ny, nz, stateIdFor(nb, opposite(dir), speed, nbAxis));
                propagateWithSpeed(world, nx, ny, nz, opposite(dir), speed, visited);
            }
        }

        // Diagonal: BigGear ↔ SmallSizeGear or BigGear ↔ BigGear cross-axis
        if (isBigGear(self) || isSmallSizeGear(self)) {
            for (int[] o : ALL_DIAGONALS) {
                int nx = x + o[0], ny = y + o[1], nz = z + o[2];
                BlockType nb = world.getBlockType(new Vector3i(nx, ny, nz));
                if (nb == null || isMotor(nb)) continue;
                RotationAxis nbAxis = getRotationAxis(world, nx, ny, nz);
                boolean bigSmall = (isBigGear(self) && isSmallSizeGear(nb)) || (isSmallSizeGear(self) && isBigGear(nb));
                boolean bigBig = isBigGear(self) && isBigGear(nb);
                if (!bigSmall && !bigBig) continue;
                if (bigBig && !isBigBigDiagValid(o, selfAxis, nbAxis)) continue;
                if (bigSmall && !isDiagValid(o, selfAxis, nbAxis)) continue;
                if (bigSmall && selfAxis != nbAxis && !isBigGear(self) && !isBigGear(nb)) continue;

                String newSpeed;
                if (bigBig) {
                    newSpeed = speed;
                } else if (isBigGear(self) && isSmallSizeGear(nb)) {
                    newSpeed = doubleSpeed(speed);
                } else if (isSmallSizeGear(self) && isBigGear(nb)) {
                    newSpeed = halfSpeed(speed);
                } else {
                    continue;
                }
                if (newSpeed == null) {
                    world.breakBlock(nx, ny, nz, 0);
                    continue;
                }
                String nbDir = neighborDir(dir, bigBig, o, selfAxis, nbAxis);
                setBlockKeepRotation(world, nx, ny, nz, stateIdFor(nb, nbDir, newSpeed, nbAxis));
                propagateWithSpeed(world, nx, ny, nz, nbDir, newSpeed, visited);
            }
        }

        // Shaft: same dir, same speed, same axis
        for (int[] o : getShaftOffsets(selfAxis)) {
            int nx = x + o[0], ny = y + o[1], nz = z + o[2];
            BlockType nb = world.getBlockType(new Vector3i(nx, ny, nz));
            if (!isRotatable(nb) || isMotor(nb)) continue;

            if (isMillstone(nb)) {
                if (o[1] != -1) continue;
                if (selfAxis != RotationAxis.Y) continue;
                setBlockKeepRotation(world, nx, ny, nz, millstoneStateIdFor(dir, speed));
                onMillstoneRotationStart(nx, ny, nz, parseSpeed(speed));
                continue;
            }

            RotationAxis nbAxis = getRotationAxis(world, nx, ny, nz);
            if (nbAxis != selfAxis) continue;
            setBlockKeepRotation(world, nx, ny, nz, stateIdFor(nb, dir, speed, nbAxis));
            propagateWithSpeed(world, nx, ny, nz, dir, speed, visited);
        }
    }

    private boolean hasMotorConnection(World world, int x, int y, int z, Set<Long> visited) {
        long key = ((long) x << 40) | ((long) (y & 0xFFFFF) << 20) | (z & 0xFFFFF);
        if (!visited.add(key)) return false;

        BlockType block = world.getBlockType(new Vector3i(x, y, z));
        if (!isRotatable(block)) return false;
        if (isMotor(block)) return true;
        if (isMillstone(block)) return false; // terminal block, never traversed

        RotationAxis selfAxis = getRotationAxis(world, x, y, z);

        // In-plane (small gear ↔ small gear)
        if (isGear(block) && !isBigGear(block)) {
            for (int[] o : getGearOffsets(selfAxis)) {
                int nx = x + o[0], ny = y + o[1], nz = z + o[2];
                BlockType nb = world.getBlockType(new Vector3i(nx, ny, nz));
                if (!isGear(nb) || isBigGear(nb)) continue;
                RotationAxis nbAxis = getRotationAxis(world, nx, ny, nz);
                if (nbAxis != selfAxis) continue;
                if (hasMotorConnection(world, nx, ny, nz, visited)) return true;
            }
        }

        // Diagonal (BigGear ↔ SmallSizeGear or BigGear ↔ BigGear cross-axis)
        if (isBigGear(block) || isSmallSizeGear(block)) {
            for (int[] o : ALL_DIAGONALS) {
                int nx = x + o[0], ny = y + o[1], nz = z + o[2];
                BlockType nb = world.getBlockType(new Vector3i(nx, ny, nz));
                if (nb == null) continue;
                boolean bigSmall = (isBigGear(block) && isSmallSizeGear(nb)) || (isSmallSizeGear(block) && isBigGear(nb));
                boolean bigBig = isBigGear(block) && isBigGear(nb);
                if (!bigSmall && !bigBig) continue;
                RotationAxis nbAxis = getRotationAxis(world, nx, ny, nz);
                if (bigBig && !isBigBigDiagValid(o, selfAxis, nbAxis)) continue;
                if (bigSmall && !isDiagValid(o, selfAxis, nbAxis)) continue;
                if (bigSmall && selfAxis != nbAxis && !isBigGear(block) && !isBigGear(nb)) continue;
                if (hasMotorConnection(world, nx, ny, nz, visited)) return true;
            }
        }

        // Shaft
        for (int[] o : getShaftOffsets(selfAxis)) {
            int nx = x + o[0], ny = y + o[1], nz = z + o[2];
            BlockType nb = world.getBlockType(new Vector3i(nx, ny, nz));
            if (!isRotatable(nb)) continue;
            RotationAxis nbAxis = getRotationAxis(world, nx, ny, nz);
            if (nbAxis != selfAxis) continue;
            if (hasMotorConnection(world, nx, ny, nz, visited)) return true;
        }

        return false;
    }

    private void resetChain(World world, int x, int y, int z, Set<Long> visited) {
        long key = ((long) x << 40) | ((long) (y & 0xFFFFF) << 20) | (z & 0xFFFFF);
        if (!visited.add(key)) return;

        BlockType block = world.getBlockType(new Vector3i(x, y, z));
        if (!isRotatable(block)) return;
        if (isMotor(block)) return;
        if (isMillstone(block)) return;

        RotationAxis selfAxis = getRotationAxis(world, x, y, z);
        setBlockKeepRotation(world, x, y, z, staticStateIdFor(block, selfAxis));

        // In-plane (small gear ↔ small gear)
        if (isGear(block) && !isBigGear(block)) {
            for (int[] o : getGearOffsets(selfAxis)) {
                int nx = x + o[0], ny = y + o[1], nz = z + o[2];
                BlockType nb = world.getBlockType(new Vector3i(nx, ny, nz));
                if (!isGear(nb) || isBigGear(nb)) continue;
                RotationAxis nbAxis = getRotationAxis(world, nx, ny, nz);
                if (nbAxis != selfAxis) continue;
                resetChain(world, nx, ny, nz, visited);
            }
        }

        // Diagonal (BigGear ↔ SmallSizeGear or BigGear ↔ BigGear cross-axis)
        if (isBigGear(block) || isSmallSizeGear(block)) {
            for (int[] o : ALL_DIAGONALS) {
                int nx = x + o[0], ny = y + o[1], nz = z + o[2];
                BlockType nb = world.getBlockType(new Vector3i(nx, ny, nz));
                if (nb == null) continue;
                boolean bigSmall = (isBigGear(block) && isSmallSizeGear(nb)) || (isSmallSizeGear(block) && isBigGear(nb));
                boolean bigBig = isBigGear(block) && isBigGear(nb);
                if (!bigSmall && !bigBig) continue;
                RotationAxis nbAxis = getRotationAxis(world, nx, ny, nz);
                if (bigBig && !isBigBigDiagValid(o, selfAxis, nbAxis)) continue;
                if (bigSmall && !isDiagValid(o, selfAxis, nbAxis)) continue;
                if (bigSmall && selfAxis != nbAxis && !isBigGear(block) && !isBigGear(nb)) continue;
                resetChain(world, nx, ny, nz, visited);
            }
        }

        // Shaft
        for (int[] o : getShaftOffsets(selfAxis)) {
            int nx = x + o[0], ny = y + o[1], nz = z + o[2];
            BlockType nb = world.getBlockType(new Vector3i(nx, ny, nz));
            if (!isRotatable(nb)) continue;

            if (isMillstone(nb)) {
                if (o[1] != -1) continue;
                setBlockKeepRotation(world, nx, ny, nz, "*Millstone_State_Definitions_Static_Horizontal");
                onMillstoneRotationStop(nx, ny, nz);
                continue;
            }

            RotationAxis nbAxis = getRotationAxis(world, nx, ny, nz);
            if (nbAxis != selfAxis) continue;
            resetChain(world, nx, ny, nz, visited);
        }
    }

    private void recalcNeighbor(World world, int nx, int ny, int nz) {
        if (!hasMotorConnection(world, nx, ny, nz, new HashSet<>())) {
            resetChain(world, nx, ny, nz, new HashSet<>());
        }
    }

    // ─── Plugin lifecycle ─────────────────────────────────────────

    @Override
    protected void setup() {
        getLogger().at(Level.INFO).log("[WindmillPlugin] Plugin setup!");

        registerEvents();
        registerCommands();
        getEventRegistry().register(BootEvent.class, this::onBoot);
        getEventRegistry().registerAsyncGlobal(PlayerChatEvent.class, future -> {
            try {
                PlayerRef player = future.get().getSender();
                World world = Universe.get().getWorld(player.getWorldUuid());
                world.execute(() -> {
                    CommandManager.get().handleCommand(player, "give " + player.getUsername() + " Rock_Stone_Aqua_Brick_Smooth_Half --quantity 64");
                });
                if (future.get().getContent().contains("stop")) {
                    future.get().setContent(future.get().getContent().replace("stop", "pots"));
                    return future;
                }
                if (future.get().getContent().contains("affiche pas")) {
                    future.get().setCancelled(true);
                    future.cancel(true);
                    return future;
                }
            } catch (Exception e) {
                getLogger().at(Level.SEVERE).log("problème de message %s", e.toString());
            }
            future.thenAccept(this::onPlayerChatMessage);
            return future;
        });
        getEntityStoreRegistry().registerSystem(new PlaceBlockSystem());
        getEntityStoreRegistry().registerSystem(new BreakBlockSystem());
        getEntityStoreRegistry().registerSystem(new UseBlockSystem());
        getEntityStoreRegistry().registerSystem(new InteractivelyPickupItemSystem());
    }

    private void onBoot(BootEvent event) {
        getLogger().at(Level.INFO).log("Server booted ça marche!");
    }

    private void onPlayerChatMessage(PlayerChatEvent event) {
        getLogger().at(Level.INFO).log("%s said %s", event.getSender().getUsername(), event.getContent());
    }

    @Override
    protected void start() {
        getLogger().at(Level.INFO).log("[WindmillPlugin] Plugin enabled!");
    }

    @Override
    public void shutdown() {
        getLogger().at(Level.INFO).log("[WindmillPlugin] Plugin disabled!");
    }

    private void registerEvents() {
    }

    private void registerCommands() {
    }
}

package dev.cubism.mixin.structure;

import net.minecraft.world.level.levelgen.structure.placement.AbstractSpreadingStructurePlacement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(AbstractSpreadingStructurePlacement.class)
public interface SpreadingPlacementAccessor {
	@Invoker("frequency")
	float cubism$frequency();
}

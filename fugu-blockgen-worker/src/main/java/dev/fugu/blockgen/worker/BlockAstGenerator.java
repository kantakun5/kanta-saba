package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockTextureAst;

/** Generates a validated {@link BlockTextureAst} for a generate/edit request. */
public interface BlockAstGenerator {
    BlockTextureAst generate(BlockGenDtos.GenerateRequest request);

    default BlockTextureAst generateForEdit(BlockGenDtos.EditRegionRequest request) {
        throw new WorkerException(dev.fugu.contracts.blocks.CustomBlockErrorCode.WORKER_UNAVAILABLE);
    }
}

package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.CustomModelAst;

/** Generates a validated {@link CustomModelAst} for a generate/edit request. */
public interface BlockAstGenerator {
    CustomModelAst generate(BlockGenDtos.GenerateRequest request);

    default CustomModelAst generateForEdit(BlockGenDtos.EditRequest request) {
        throw new WorkerException(dev.fugu.contracts.blocks.CustomBlockErrorCode.WORKER_UNAVAILABLE);
    }
}

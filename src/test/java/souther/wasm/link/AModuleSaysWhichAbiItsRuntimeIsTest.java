package souther.wasm.link;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.jupiter.api.Test;
import souther.wasm.Compiled;
import souther.wasm.Running;
import souther.wasm.abi.RuntimeAbi;

/**
 * Which ABI a module's runtime is, said by the module where a host reads it before running it.
 *
 * <p>A host asking the runtime itself has to instantiate the module first, which runs it; so the
 * link says it in a section of its own, as the ABI the runtime it linked in was found to be.
 */
class AModuleSaysWhichAbiItsRuntimeIsTest {

    @Test
    void saysTheAbiOfTheRuntimeItLinkedInAsFourBytesLittleEndian() {
        byte[] module = Compiled.module(Compiled.program(List.of("""
                module said

                behavior one : (n: Int) -> Int

                let one (n) = n
                """)));

        byte[] said = Running.customSectionBytes(module, Linker.ABI);

        assertThat(said).hasSize(4);
        assertThat(ByteBuffer.wrap(said).order(ByteOrder.LITTLE_ENDIAN).getInt()).isEqualTo(RuntimeAbi.VERSION);
        assertThat(Running.linked(module).call(RuntimeAbi.ABI_VERSION)).isEqualTo(RuntimeAbi.VERSION);
    }
}

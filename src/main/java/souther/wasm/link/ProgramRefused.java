package souther.wasm.link;

/**
 * A program Souther took that cannot cross as the interface it is asked to be written as: a name
 * WIT does not write, two things an interface would give one name, a type that holds itself where
 * it crosses.
 *
 * <p>Thrown where that is known to be the program's, and nowhere else. The checks that find it
 * are the same ones that find this backend handing itself something wrong, so what a check
 * failed does not say whose it was; who was to make it hold does, and that is said by throwing
 * this. Everything else this backend throws is its own failure, and is not read as a program
 * refused by its type.
 *
 * <p>Neither a program the language refuses, which a compile says, nor one this backend has not
 * got round to writing ({@code NotLowered}): the program is asked to cross something it cannot,
 * and nothing written here later changes that.
 */
public final class ProgramRefused extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Refuses the program for {@code reason}.
     *
     * @param reason what the program asks of the interface that it cannot have
     */
    public ProgramRefused(String reason) {
        super(reason);
    }
}

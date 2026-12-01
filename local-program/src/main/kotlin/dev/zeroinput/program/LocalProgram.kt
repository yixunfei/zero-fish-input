package dev.zeroinput.program

/** An expression evaluator with no host capabilities. All input and output are plain text. */
object LocalProgram {
    const val MAX_SOURCE_BYTES = 16 * 1024
    const val MAX_DATA_BYTES = 32 * 1024
    const val TIMEOUT_MILLIS = 1_000L

    enum class Mode { VALIDATE, RUN }
    enum class Input { SOURCE, PARAMETERS }
    enum class Error {
        SYNTAX, INVALID_UNICODE, UNKNOWN_VARIABLE, DUPLICATE_FIELD, TYPE_MISMATCH, MISSING_FIELD,
        NUMBER_RANGE, DIVISION_BY_ZERO, INPUT_SIZE, DEPTH, NODES, COLLECTION, STEPS, MEMORY,
        OUTPUT_SIZE, TIMEOUT, STOPPED,
    }

    sealed interface Outcome {
        data object Validated : Outcome
        data class Result(val json: String) : Outcome
        data class Failed(val error: Error, val input: Input? = null, val offset: Int? = null) : Outcome
    }

    /**
     * [acceptedAtNanos] is the monotonic System.nanoTime sample at admission, before dispatch.
     * Failure offsets are zero-based UTF-16 positions in the corresponding input.
     */
    fun execute(
        source: String,
        parameters: String,
        mode: Mode,
        acceptedAtNanos: Long,
        stopped: () -> Boolean,
    ): Outcome = execute(source, parameters, mode, ProgramBudget(acceptedAtNanos, stopped))

    internal fun execute(source: String, parameters: String, mode: Mode, budget: ProgramBudget): Outcome = try {
        budget.checkpoint()
        val program = ExpressionParser(Lexer(source, Input.SOURCE, budget), budget).parse()
        val input = ParameterParser(Lexer(parameters, Input.PARAMETERS, budget), budget).parse()
        val outcome = if (mode == Mode.VALIDATE) Outcome.Validated else {
            val value = Interpreter(input, budget).evaluate(program)
            Outcome.Result(JsonOutput(budget).encode(value))
        }
        budget.checkpoint()
        outcome
    } catch (failure: ProgramFailure) {
        failure.outcome
    }
}

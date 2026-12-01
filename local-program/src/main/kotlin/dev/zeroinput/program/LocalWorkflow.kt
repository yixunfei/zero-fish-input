package dev.zeroinput.program

import dev.zeroinput.program.LocalProgram.Input
import dev.zeroinput.program.LocalProgram.Mode
import dev.zeroinput.program.LocalProgram.Outcome

/** A plan has one normalized CSV input. All steps only transform named JSON values. */
object LocalWorkflow {
    enum class ColumnType { TEXT, DECIMAL }
    data class Column(val name: String, val type: ColumnType)
    data class Step(val name: String, val inputs: List<String>, val expression: String)
    class Template internal constructor(val columns: List<Column>, val steps: List<Step>)

    private val identifier = Regex("[A-Za-z_][A-Za-z_0-9]{0,31}")
    private val keywords = setOf("let", "if", "then", "else", "true", "false", "null")

    fun compile(columns: String, steps: String, stopped: () -> Boolean): Template? {
        val started = System.nanoTime()
        return bounded {
            val budget = ProgramBudget(started, stopped)
            budget.measure(columns, 2_048, Input.SOURCE)
            budget.measure(steps, LocalProgram.MAX_SOURCE_BYTES, Input.SOURCE)
            val mapping = lines(columns, 16).map {
                val parts = it.split(':', limit = 2).map(String::trim)
                require(parts.size == 2 && validName(parts[0]))
                val type = when (parts[1]) {
                    "text" -> ColumnType.TEXT
                    "decimal" -> ColumnType.DECIMAL
                    else -> throw InvalidWorkflow()
                }
                Column(parts[0], type)
            }
            require(mapping.distinctBy { it.name }.size == mapping.size)
            val available = mutableSetOf("rows")
            val plan = lines(steps, 8).map { line ->
                val head = line.substringBefore('=').trim()
                require(head.endsWith(')') && '=' in line)
                val name = head.substringBefore('(').trim()
                require(validName(name) && name !in available && '(' in head)
                val inputs = head.substringAfter('(').dropLast(1).trim()
                    .let { list -> if (list.isEmpty()) emptyList() else list.split(',').map(String::trim) }
                require(inputs.all { it in available } && inputs.distinct().size == inputs.size)
                val expression = line.substringAfter('=').trim()
                require(LocalProgram.execute(expression, "{}", Mode.VALIDATE, started, stopped) == Outcome.Validated)
                available.add(name)
                Step(name, inputs, expression)
            }
            Template(mapping, plan)
        }
    }

    fun run(template: Template, csv: String, stopped: () -> Boolean): String? = bounded {
        val budget = ProgramBudget(System.nanoTime(), stopped)
        val values = linkedMapOf("rows" to CsvInput(csv, budget).encode(template.columns))
        var retained = byteSize(values.getValue("rows"))
        for (step in template.steps) {
            require(!stopped())
            val accepted = System.nanoTime()
            val parameters = parameters(step, values)
            val result = LocalProgram.execute(step.expression, parameters, Mode.RUN, accepted, stopped)
                as? Outcome.Result ?: throw InvalidWorkflow()
            retained += byteSize(result.json)
            require(retained <= 256 * 1024)
            values[step.name] = result.json
        }
        require(!stopped())
        values.getValue(template.steps.last().name)
    }

    private fun parameters(step: Step, values: Map<String, String>): String {
        val size = 2 + (step.inputs.size - 1).coerceAtLeast(0) + step.inputs.sumOf {
            it.length + 3 + byteSize(values.getValue(it))
        }
        require(size <= LocalProgram.MAX_DATA_BYTES)
        return step.inputs.joinToString(",", "{", "}") { "\"" + it + "\":" + values.getValue(it) }
    }

    private fun byteSize(value: String) = value.toByteArray(Charsets.UTF_8).size
    private fun validName(value: String) = identifier.matches(value) && value !in keywords

    private fun lines(input: String, count: Int): List<String> =
        input.lineSequence().map(String::trim).filter(String::isNotEmpty).take(count + 1).toList().also {
            require(it.size in 1..count)
        }

    private inline fun <T> bounded(block: () -> T): T? = try {
        block()
    } catch (_: InvalidWorkflow) {
        null
    } catch (_: ProgramFailure) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private class InvalidWorkflow : RuntimeException(null, null, false, false)
}

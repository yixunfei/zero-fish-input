package dev.zeroinput.ime.ai.program

internal object AiLocalProgramExample {
    val source = """
        let totals = map(input.items, item => { name: item.name, total: item.quantity * item.price });
        sortBy(totals, item => item.total)
    """.trimIndent()

    val parameters = """
        {
          "items": [
            {"name": "Notebook", "quantity": 2, "price": 4.5},
            {"name": "Clips", "quantity": 3, "price": 1.25},
            {"name": "Pencil", "quantity": 3, "price": 3}
          ]
        }
    """.trimIndent()
}

package com.rotalex.videostudio.core.engine.mcp2

/**
 * Recipes: reusable, reviewable automation graphs over operations.
 *
 * A recipe is how a creator teaches the factory a workflow once ("weekly
 * batch: duplicate template, set script, validate, render, schedule") and an
 * AI agent then runs it with variables. Recipes are data, not code: steps
 * name catalog tools, arguments are templates over variables and prior step
 * outputs, conditions are a small safe expression language, loops are
 * bounded, and every step may declare a compensation for rollback.
 *
 * Safety properties: the graph is validated before it can be saved (unknown
 * tools, cycles, unbound variables, unbounded loops), a whole-recipe dry-run
 * plan precedes execution, approval gates can sit on individual steps, and
 * execution checkpoints after each step so a crashed run resumes instead of
 * restarting (and double-publishing).
 */
data class RecipeVariable(
    val name: String,
    val schema: Schema,
    val required: Boolean = true,
    val default: JsonValue? = null,
    val description: String = "",
) {
    init {
        require(name.matches(Regex("[a-z][a-zA-Z0-9_]*"))) { "invalid variable name: $name" }
    }
}

sealed interface RecipeStep {
    val id: String
    val title: String
}

data class ToolStep(
    override val id: String,
    override val title: String,
    val toolName: String,
    /** Argument template: strings may contain {{var}} and {{steps.id.field}}. */
    val arguments: JsonObject = JsonObject.EMPTY,
    /** Output binding name; defaults to the step id. */
    val bindAs: String? = null,
    val condition: String? = null,
    val requiresApproval: Boolean = false,
    /** Tool that undoes this step, with its own argument template. */
    val compensationTool: String? = null,
    val compensationArguments: JsonObject = JsonObject.EMPTY,
    val retry: RetryPolicy = RetryPolicy.NONE,
    /** Continue the recipe even if this step fails (recorded, not hidden). */
    val continueOnError: Boolean = false,
    val dependsOn: Set<String> = emptySet(),
) : RecipeStep

data class ForEachStep(
    override val id: String,
    override val title: String,
    /** Template resolving to an array, e.g. "{{topics}}" or "{{steps.list.items}}". */
    val itemsTemplate: String,
    val itemVariable: String = "item",
    val body: List<ToolStep>,
    val maxIterations: Int = 50,
    val condition: String? = null,
    val dependsOn: Set<String> = emptySet(),
) : RecipeStep {
    init {
        require(maxIterations in 1..500) { "maxIterations must be 1..500" }
    }
}

data class ApprovalGateStep(
    override val id: String,
    override val title: String,
    val message: String,
    val dependsOn: Set<String> = emptySet(),
) : RecipeStep

data class Recipe(
    val name: String,
    val description: String = "",
    val variables: List<RecipeVariable> = emptyList(),
    val steps: List<RecipeStep>,
    val version: SemVer = SemVer(1, 0, 0),
) {
    init {
        require(name.isNotBlank()) { "recipe name must not be blank" }
        require(steps.isNotEmpty()) { "recipe needs at least one step" }
        val ids = steps.map { it.id }
        require(ids.distinct().size == ids.size) { "duplicate step ids: ${ids.groupBy { it }.filterValues { it.size > 1 }.keys}" }
        require(variables.map { it.name }.distinct().size == variables.size) { "duplicate variable names" }
    }

    fun step(id: String): RecipeStep? = steps.firstOrNull { it.id == id }

    /** All tool names the recipe can invoke, including compensations. */
    fun toolsUsed(): Set<String> {
        val tools = HashSet<String>()
        for (step in steps) {
            when (step) {
                is ToolStep -> {
                    tools.add(step.toolName)
                    step.compensationTool?.let { tools.add(it) }
                }
                is ForEachStep -> step.body.forEach { tools.add(it.toolName) }
                is ApprovalGateStep -> Unit
            }
        }
        return tools
    }

    /** Highest risk tier among its tools; drives run-level approval. */
    fun maxRiskTier(registry: OperationRegistry): RiskTier =
        toolsUsed()
            .mapNotNull { registry.get(it)?.riskTier }
            .maxByOrNull { it.level } ?: RiskTier.READ
}

/** Template rendering: {{name}}, {{steps.id.path}}, {{item.field}}. */
object Templates {
    private val PLACEHOLDER = Regex("\\{\\{\\s*([A-Za-z0-9_.]+)\\s*}}")

    fun placeholdersIn(text: String): Set<String> = PLACEHOLDER.findAll(text).map { it.groupValues[1] }.toSet()

    fun placeholdersIn(value: JsonValue): Set<String> =
        when (value) {
            is JsonString -> placeholdersIn(value.value)
            is JsonArray -> value.items.flatMap { placeholdersIn(it) }.toSet()
            is JsonObject ->
                value.fields.values
                    .flatMap { placeholdersIn(it) }
                    .toSet()
            else -> emptySet()
        }

    /**
     * Renders a template value against [scope] (nested JSON). A string that
     * is exactly one placeholder keeps the referenced value's type (so a
     * number stays a number); embedded placeholders interpolate as text.
     */
    fun render(
        value: JsonValue,
        scope: JsonObject,
    ): Outcome<JsonValue> {
        return when (value) {
            is JsonString -> renderString(value.value, scope)
            is JsonArray -> {
                val out = ArrayList<JsonValue>()
                for (item in value.items) {
                    when (val rendered = render(item, scope)) {
                        is Outcome.Ok -> out.add(rendered.value)
                        is Outcome.Err -> return rendered
                    }
                }
                Outcome.ok(JsonArray(out))
            }
            is JsonObject -> {
                val out = LinkedHashMap<String, JsonValue>()
                for ((key, fieldValue) in value.fields) {
                    when (val rendered = render(fieldValue, scope)) {
                        is Outcome.Ok -> out[key] = rendered.value
                        is Outcome.Err -> return rendered
                    }
                }
                Outcome.ok(JsonObject(out))
            }
            else -> Outcome.ok(value)
        }
    }

    fun renderString(
        text: String,
        scope: JsonObject,
    ): Outcome<JsonValue> {
        val matches = PLACEHOLDER.findAll(text).toList()
        if (matches.isEmpty()) return Outcome.ok(jStr(text))
        if (matches.size == 1 && matches[0].value == text.trim()) {
            val path = matches[0].groupValues[1]
            val resolved =
                resolve(path, scope)
                    ?: return Outcome.err(unbound(path))
            return Outcome.ok(resolved)
        }
        var result = text
        for (match in matches) {
            val path = match.groupValues[1]
            val resolved = resolve(path, scope) ?: return Outcome.err(unbound(path))
            val replacement =
                when (resolved) {
                    is JsonString -> resolved.value
                    JsonNull -> ""
                    else -> resolved.canonical()
                }
            result = result.replace(match.value, replacement)
        }
        return Outcome.ok(jStr(result))
    }

    fun resolve(
        path: String,
        scope: JsonObject,
    ): JsonValue? {
        var current: JsonValue = scope
        for (segment in path.split(".")) {
            current =
                when (current) {
                    is JsonObject -> current.fields[segment] ?: return null
                    is JsonArray -> segment.toIntOrNull()?.let { current.items.getOrNull(it) } ?: return null
                    else -> return null
                }
        }
        return current
    }

    private fun unbound(path: String): McpFailure =
        McpFailure(
            ErrorKind.VALIDATION_FAILED,
            "unbound_template_variable",
            "template variable '{{$path}}' has no value",
            hint = "Pass the variable when running the recipe, or bind it from an earlier step.",
        )
}

/**
 * Safe condition expressions for steps: comparisons over scope values with
 * and/or/not and parentheses. No function calls, no arithmetic beyond
 * comparison — a recipe must never become a code-execution channel.
 *
 * Grammar: expr := or; or := and ("or" and)*; and := unary ("and" unary)*;
 * unary := "not" unary | "(" expr ")" | comparison;
 * comparison := operand (op operand)?; operand := path | number | 'string'
 * | true | false | null; op := == != < <= > >= contains
 */
object Conditions {
    fun evaluate(
        expression: String,
        scope: JsonObject,
    ): Outcome<Boolean> {
        val parser = Parser(tokenize(expression), scope, expression)
        return try {
            val value = parser.parseExpression()
            parser.expectEnd()
            Outcome.ok(value)
        } catch (e: ConditionException) {
            Outcome.err(McpFailure.invalidParams("invalid condition '$expression': ${e.message}"))
        }
    }

    /** Paths referenced by an expression, for validation. */
    fun referencedPaths(expression: String): Set<String> = tokenize(expression).filterIsInstance<Token.Path>().map { it.text }.toSet()

    fun isWellFormed(expression: String): Boolean =
        evaluate(expression, JsonObject.EMPTY).let {
            // Unbound paths evaluate as null; only syntax errors fail here.
            it is Outcome.Ok ||
                (
                    it.failureOrNull()?.message?.let { msg ->
                        "unbound" in msg || "cannot order" in msg
                    } == true
                )
        }

    private class ConditionException(
        message: String,
    ) : Exception(message)

    private sealed interface Token {
        data class Path(
            val text: String,
        ) : Token

        data class Number(
            val value: Double,
        ) : Token

        data class Str(
            val value: String,
        ) : Token

        data class Op(
            val symbol: String,
        ) : Token

        data object And : Token

        data object Or : Token

        data object Not : Token

        data object LParen : Token

        data object RParen : Token

        data class Bool(
            val value: Boolean,
        ) : Token

        data object Null : Token
    }

    private fun tokenize(expression: String): List<Token> {
        val tokens = ArrayList<Token>()
        var i = 0
        while (i < expression.length) {
            val c = expression[i]
            when {
                c.isWhitespace() -> i++
                c == '(' -> {
                    tokens.add(Token.LParen)
                    i++
                }
                c == ')' -> {
                    tokens.add(Token.RParen)
                    i++
                }
                c == '\'' || c == '"' -> {
                    val end = expression.indexOf(c, i + 1)
                    if (end == -1) throw ConditionException("unterminated string")
                    tokens.add(Token.Str(expression.substring(i + 1, end)))
                    i = end + 1
                }
                expression.startsWith("==", i) -> {
                    tokens.add(Token.Op("=="))
                    i += 2
                }
                expression.startsWith("!=", i) -> {
                    tokens.add(Token.Op("!="))
                    i += 2
                }
                expression.startsWith("<=", i) -> {
                    tokens.add(Token.Op("<="))
                    i += 2
                }
                expression.startsWith(">=", i) -> {
                    tokens.add(Token.Op(">="))
                    i += 2
                }
                c == '<' || c == '>' -> {
                    tokens.add(Token.Op(c.toString()))
                    i++
                }
                c.isDigit() || (c == '-' && i + 1 < expression.length && expression[i + 1].isDigit()) -> {
                    var j = i + 1
                    while (j < expression.length && (expression[j].isDigit() || expression[j] == '.')) j++
                    tokens.add(Token.Number(expression.substring(i, j).toDouble()))
                    i = j
                }
                c.isLetter() || c == '_' -> {
                    var j = i
                    while (j < expression.length &&
                        (expression[j].isLetterOrDigit() || expression[j] == '_' || expression[j] == '.')
                    ) {
                        j++
                    }
                    when (val word = expression.substring(i, j)) {
                        "and" -> tokens.add(Token.And)
                        "or" -> tokens.add(Token.Or)
                        "not" -> tokens.add(Token.Not)
                        "contains" -> tokens.add(Token.Op("contains"))
                        "true" -> tokens.add(Token.Bool(true))
                        "false" -> tokens.add(Token.Bool(false))
                        "null" -> tokens.add(Token.Null)
                        else -> tokens.add(Token.Path(word))
                    }
                    i = j
                }
                else -> throw ConditionException("unexpected character '$c'")
            }
        }
        return tokens
    }

    private class Parser(
        private val tokens: List<Token>,
        private val scope: JsonObject,
        private val source: String,
    ) {
        private var pos = 0

        private fun peek(): Token? = tokens.getOrNull(pos)

        private fun next(): Token = tokens.getOrNull(pos++) ?: throw ConditionException("unexpected end")

        fun expectEnd() {
            if (pos != tokens.size) throw ConditionException("trailing tokens")
        }

        fun parseExpression(): Boolean = parseOr()

        private fun parseOr(): Boolean {
            var value = parseAnd()
            while (peek() == Token.Or) {
                next()
                val rhs = parseAnd()
                value = value || rhs
            }
            return value
        }

        private fun parseAnd(): Boolean {
            var value = parseUnary()
            while (peek() == Token.And) {
                next()
                val rhs = parseUnary()
                value = value && rhs
            }
            return value
        }

        private fun parseUnary(): Boolean =
            when (peek()) {
                Token.Not -> {
                    next()
                    !parseUnary()
                }
                Token.LParen -> {
                    next()
                    val value = parseExpression()
                    if (next() != Token.RParen) throw ConditionException("expected ')'")
                    value
                }
                else -> parseComparison()
            }

        private fun operand(): JsonValue =
            when (val token = next()) {
                is Token.Path -> Templates.resolve(token.text, scope) ?: JsonNull
                is Token.Number -> jNum(token.value)
                is Token.Str -> jStr(token.value)
                is Token.Bool -> jBool(token.value)
                Token.Null -> JsonNull
                else -> throw ConditionException("expected a value, got $token in '$source'")
            }

        private fun parseComparison(): Boolean {
            val left = operand()
            val op = peek() as? Token.Op ?: return truthy(left)
            next()
            val right = operand()
            return compare(left, op.symbol, right)
        }

        private fun truthy(value: JsonValue): Boolean =
            when (value) {
                JsonNull -> false
                is JsonBool -> value.value
                is JsonNumber -> value.value != 0.0
                is JsonString -> value.value.isNotEmpty()
                is JsonArray -> value.items.isNotEmpty()
                is JsonObject -> value.fields.isNotEmpty()
            }

        private fun compare(
            left: JsonValue,
            op: String,
            right: JsonValue,
        ): Boolean =
            when (op) {
                "==" -> left == right
                "!=" -> left != right
                "contains" ->
                    when {
                        left is JsonString && right is JsonString -> right.value in left.value
                        left is JsonArray -> left.items.any { it == right }
                        else -> false
                    }
                "<", "<=", ">", ">=" -> {
                    val cmp =
                        when {
                            left is JsonNumber && right is JsonNumber -> left.value.compareTo(right.value)
                            left is JsonString && right is JsonString -> left.value.compareTo(right.value)
                            else -> throw ConditionException("cannot order ${left.canonical()} $op ${right.canonical()}")
                        }
                    when (op) {
                        "<" -> cmp < 0
                        "<=" -> cmp <= 0
                        ">" -> cmp > 0
                        else -> cmp >= 0
                    }
                }
                else -> throw ConditionException("unknown operator $op")
            }
    }
}

/** Static validation of a recipe against the catalog before it can be saved/run. */
object RecipeValidator {
    fun validate(
        recipe: Recipe,
        registry: OperationRegistry,
    ): List<String> {
        val problems = ArrayList<String>()
        // Loop body steps publish outputs under their own id (last iteration
        // wins in the runner), so they are referenceable like top-level steps.
        val stepIds =
            recipe.steps
                .flatMap { step ->
                    if (step is ForEachStep) listOf(step.id) + step.body.map { it.id } else listOf(step.id)
                }.toSet()
        val variableNames = recipe.variables.map { it.name }.toSet()

        for (step in recipe.steps) {
            val dependencies =
                when (step) {
                    is ToolStep -> step.dependsOn
                    is ForEachStep -> step.dependsOn
                    is ApprovalGateStep -> step.dependsOn
                }
            for (dependency in dependencies) {
                if (dependency !in stepIds) problems.add("step ${step.id}: depends on unknown step $dependency")
                if (dependency == step.id) problems.add("step ${step.id}: depends on itself")
            }
        }
        findCycle(recipe)?.let { problems.add("dependency cycle: ${it.joinToString(" -> ")}") }

        fun checkToolStep(
            step: ToolStep,
            inLoop: Boolean,
            loopVariable: String?,
        ) {
            val descriptor = registry.get(step.toolName)
            if (descriptor == null) {
                problems.add("step ${step.id}: unknown tool ${step.toolName}")
            }
            step.compensationTool?.let {
                if (registry.get(it) == null) problems.add("step ${step.id}: unknown compensation tool $it")
            }
            val placeholders = Templates.placeholdersIn(step.arguments)
            for (placeholder in placeholders) {
                val root = placeholder.substringBefore('.')
                val known =
                    root in variableNames ||
                        root == "steps" ||
                        (inLoop && root == loopVariable) ||
                        root in stepIds
                if (!known) {
                    problems.add("step ${step.id}: template variable '{{$placeholder}}' is not declared")
                }
                if (root == "steps") {
                    val referenced = placeholder.split(".").getOrNull(1)
                    if (referenced != null && referenced !in stepIds) {
                        problems.add("step ${step.id}: references output of unknown step $referenced")
                    }
                }
            }
            step.condition?.let { condition ->
                if (!Conditions.isWellFormed(condition)) {
                    problems.add("step ${step.id}: malformed condition '$condition'")
                }
            }
            if (descriptor != null && descriptor.riskTier == RiskTier.PUBLISH && !step.requiresApproval) {
                problems.add("step ${step.id}: publish tool ${step.toolName} must set requiresApproval")
            }
        }

        for (step in recipe.steps) {
            when (step) {
                is ToolStep -> checkToolStep(step, inLoop = false, loopVariable = null)
                is ForEachStep -> {
                    if (step.body.isEmpty()) problems.add("step ${step.id}: loop body is empty")
                    step.body.forEach { checkToolStep(it, inLoop = true, loopVariable = step.itemVariable) }
                    val roots = Templates.placeholdersIn(step.itemsTemplate).map { it.substringBefore('.') }
                    for (root in roots) {
                        if (root !in variableNames && root != "steps" && root !in stepIds) {
                            problems.add("step ${step.id}: loop items variable '$root' is not declared")
                        }
                    }
                }
                is ApprovalGateStep -> {
                    if (step.message.isBlank()) problems.add("step ${step.id}: approval gate needs a message")
                }
            }
        }
        return problems
    }

    /** Topological order honoring dependsOn; declaration order breaks ties. */
    fun executionOrder(recipe: Recipe): Outcome<List<RecipeStep>> {
        val remaining = recipe.steps.toMutableList()
        val done = HashSet<String>()
        val ordered = ArrayList<RecipeStep>()
        while (remaining.isNotEmpty()) {
            val ready =
                remaining.filter { step ->
                    dependenciesOf(step).all { it in done }
                }
            if (ready.isEmpty()) {
                return Outcome.err(
                    McpFailure.invalidParams(
                        "recipe has a dependency cycle among: ${remaining.map { it.id }}",
                    ),
                )
            }
            val next = ready.first()
            ordered.add(next)
            done.add(next.id)
            remaining.remove(next)
        }
        return Outcome.ok(ordered)
    }

    fun dependenciesOf(step: RecipeStep): Set<String> =
        when (step) {
            is ToolStep -> step.dependsOn
            is ForEachStep -> step.dependsOn
            is ApprovalGateStep -> step.dependsOn
        }

    private fun findCycle(recipe: Recipe): List<String>? {
        val byId = recipe.steps.associateBy { it.id }
        val visiting = HashSet<String>()
        val visited = HashSet<String>()

        fun dfs(
            id: String,
            path: List<String>,
        ): List<String>? {
            if (id in visiting) return path + id
            if (id in visited) return null
            visiting.add(id)
            val step = byId[id] ?: return null
            for (dependency in dependenciesOf(step)) {
                dfs(dependency, path + id)?.let { return it }
            }
            visiting.remove(id)
            visited.add(id)
            return null
        }
        for (step in recipe.steps) {
            dfs(step.id, emptyList())?.let { return it }
        }
        return null
    }
}

/** Whole-recipe dry-run plan: ordered steps with rendered arguments and cost. */
data class RecipePlan(
    val recipeName: String,
    val steps: List<PlannedStep>,
    val estimatedCostUnits: Long,
    val maxRiskTier: RiskTier,
    val requiresApproval: Boolean,
    val warnings: List<String>,
) {
    data class PlannedStep(
        val stepId: String,
        val title: String,
        val toolName: String,
        val renderedArguments: JsonObject?,
        val estimatedCostUnits: Long,
        val riskTier: RiskTier,
        val note: String? = null,
    ) {
        fun toJson(): JsonObject =
            jObj(
                "stepId" to jStr(stepId),
                "title" to jStr(title),
                "toolName" to jStr(toolName),
                "arguments" to (renderedArguments ?: JsonNull),
                "estimatedCostUnits" to jNum(estimatedCostUnits),
                "riskTier" to jStr(riskTier.label),
                "note" to note.toJson(),
            )
    }

    fun toJson(): JsonObject =
        jObj(
            "recipeName" to jStr(recipeName),
            "steps" to JsonArray(steps.map { it.toJson() }),
            "estimatedCostUnits" to jNum(estimatedCostUnits),
            "maxRiskTier" to jStr(maxRiskTier.label),
            "requiresApproval" to jBool(requiresApproval),
            "warnings" to warnings.toJsonArray(),
        )
}

object RecipePlanner {
    fun plan(
        recipe: Recipe,
        variables: JsonObject,
        registry: OperationRegistry,
    ): RecipePlan {
        val scope = bindVariables(recipe, variables).valueOrNull() ?: variables
        val ordered = RecipeValidator.executionOrder(recipe).valueOrNull() ?: recipe.steps
        val planned = ArrayList<RecipePlan.PlannedStep>()
        val warnings = ArrayList<String>()
        var totalCost = 0L
        var requiresApproval = false

        fun planToolStep(
            step: ToolStep,
            note: String?,
        ) {
            val descriptor = registry.get(step.toolName)
            if (descriptor == null) {
                warnings.add("step ${step.id}: unknown tool ${step.toolName}")
                return
            }
            val rendered = Templates.render(step.arguments, scope).valueOrNull() as? JsonObject
            if (rendered == null) {
                warnings.add("step ${step.id}: arguments cannot be fully rendered yet (depend on earlier outputs)")
            }
            val cost = descriptor.costModel.estimate(rendered ?: JsonObject.EMPTY)
            totalCost += cost
            if (step.requiresApproval || descriptor.needsApprovalByDefault) requiresApproval = true
            planned.add(
                RecipePlan.PlannedStep(
                    stepId = step.id,
                    title = step.title,
                    toolName = step.toolName,
                    renderedArguments = rendered,
                    estimatedCostUnits = cost,
                    riskTier = descriptor.riskTier,
                    note = note,
                ),
            )
        }

        for (step in ordered) {
            when (step) {
                is ToolStep -> planToolStep(step, step.condition?.let { "only if: $it" })
                is ForEachStep -> {
                    val items = Templates.renderString(step.itemsTemplate, scope).valueOrNull()
                    val count = (items as? JsonArray)?.items?.size
                    if (count == null) {
                        warnings.add("step ${step.id}: loop size unknown until run time (max ${step.maxIterations})")
                    }
                    step.body.forEach { bodyStep ->
                        planToolStep(bodyStep, "for each item (x${count ?: step.maxIterations} max)")
                    }
                    if (count != null && count > 1) {
                        // planToolStep counted one iteration; scale the rest.
                        val perIteration =
                            step.body.sumOf { bodyStep ->
                                registry
                                    .get(bodyStep.toolName)
                                    ?.costModel
                                    ?.estimate(JsonObject.EMPTY) ?: 0
                            }
                        totalCost += perIteration * (count - 1)
                    }
                }
                is ApprovalGateStep -> {
                    requiresApproval = true
                    planned.add(
                        RecipePlan.PlannedStep(
                            stepId = step.id,
                            title = step.title,
                            toolName = "(approval gate)",
                            renderedArguments = null,
                            estimatedCostUnits = 0,
                            riskTier = RiskTier.READ,
                            note = step.message,
                        ),
                    )
                }
            }
        }
        return RecipePlan(
            recipeName = recipe.name,
            steps = planned,
            estimatedCostUnits = totalCost,
            maxRiskTier = recipe.maxRiskTier(registry),
            requiresApproval = requiresApproval,
            warnings = warnings,
        )
    }

    /** Validates and binds run variables against the recipe declaration. */
    fun bindVariables(
        recipe: Recipe,
        provided: JsonObject,
    ): Outcome<JsonObject> {
        val bound = LinkedHashMap<String, JsonValue>()
        val problems = ArrayList<String>()
        for (variable in recipe.variables) {
            val value = provided[variable.name] ?: variable.default
            if (value == null) {
                if (variable.required) problems.add("missing required variable '${variable.name}'")
                continue
            }
            val validation = SchemaValidator().validate(variable.schema, value)
            if (!validation.isValid) {
                problems.add("variable '${variable.name}': ${validation.summary()}")
            } else {
                bound[variable.name] = value
            }
        }
        val unknown = provided.fields.keys - recipe.variables.map { it.name }.toSet()
        if (unknown.isNotEmpty()) problems.add("unknown variables: ${unknown.sorted()}")
        if (problems.isNotEmpty()) {
            return Outcome.err(
                McpFailure(
                    ErrorKind.VALIDATION_FAILED,
                    "recipe_variables_invalid",
                    problems.joinToString("; "),
                ),
            )
        }
        return Outcome.ok(JsonObject(bound))
    }
}

/** JSON codec for recipes, so they can be stored, diffed and shared as data. */
object RecipeCodec {
    fun encode(recipe: Recipe): JsonObject =
        jObj(
            "name" to jStr(recipe.name),
            "description" to jStr(recipe.description),
            "version" to jStr(recipe.version.toString()),
            "variables" to
                JsonArray(
                    recipe.variables.map { variable ->
                        jObj(
                            "name" to jStr(variable.name),
                            "schema" to variable.schema.toJson(),
                            "required" to jBool(variable.required),
                            "default" to (variable.default ?: JsonNull),
                            "description" to jStr(variable.description),
                        )
                    },
                ),
            "steps" to JsonArray(recipe.steps.map { encodeStep(it) }),
        )

    private fun encodeStep(step: RecipeStep): JsonObject =
        when (step) {
            is ToolStep ->
                jObj(
                    "kind" to jStr("tool"),
                    "id" to jStr(step.id),
                    "title" to jStr(step.title),
                    "tool" to jStr(step.toolName),
                    "arguments" to step.arguments,
                    "bindAs" to step.bindAs.toJson(),
                    "condition" to step.condition.toJson(),
                    "requiresApproval" to jBool(step.requiresApproval),
                    "compensationTool" to step.compensationTool.toJson(),
                    "compensationArguments" to step.compensationArguments,
                    "continueOnError" to jBool(step.continueOnError),
                    "dependsOn" to step.dependsOn.sorted().toJsonArray(),
                )
            is ForEachStep ->
                jObj(
                    "kind" to jStr("forEach"),
                    "id" to jStr(step.id),
                    "title" to jStr(step.title),
                    "items" to jStr(step.itemsTemplate),
                    "itemVariable" to jStr(step.itemVariable),
                    "maxIterations" to jNum(step.maxIterations),
                    "condition" to step.condition.toJson(),
                    "dependsOn" to step.dependsOn.sorted().toJsonArray(),
                    "body" to JsonArray(step.body.map { encodeStep(it) }),
                )
            is ApprovalGateStep ->
                jObj(
                    "kind" to jStr("approvalGate"),
                    "id" to jStr(step.id),
                    "title" to jStr(step.title),
                    "message" to jStr(step.message),
                    "dependsOn" to step.dependsOn.sorted().toJsonArray(),
                )
        }

    fun decode(
        json: JsonObject,
        fallbackName: String,
    ): Outcome<Recipe> {
        return try {
            val variables =
                (json.arr("variables")?.items ?: emptyList()).map { item ->
                    val obj =
                        item as? JsonObject
                            ?: return Outcome.err(McpFailure.invalidParams("recipe variable must be an object"))
                    RecipeVariable(
                        name =
                            obj.string("name")
                                ?: return Outcome.err(McpFailure.invalidParams("recipe variable needs a name")),
                        schema = obj.obj("schema")?.let { SchemaCodec.decode(it) } ?: AnySchema,
                        required = obj.bool("required") ?: true,
                        default = obj["default"]?.takeIf { it != JsonNull },
                        description = obj.string("description") ?: "",
                    )
                }
            val steps =
                (json.arr("steps")?.items ?: emptyList()).map { item ->
                    val obj =
                        item as? JsonObject
                            ?: return Outcome.err(McpFailure.invalidParams("recipe step must be an object"))
                    decodeStep(obj).getOrThrow()
                }
            if (steps.isEmpty()) {
                return Outcome.err(McpFailure.invalidParams("recipe definition has no steps"))
            }
            Outcome.ok(
                Recipe(
                    name = json.string("name") ?: fallbackName,
                    description = json.string("description") ?: "",
                    variables = variables,
                    steps = steps,
                    version = json.string("version")?.let { SemVer.parse(it) } ?: SemVer(1, 0, 0),
                ),
            )
        } catch (e: McpFailure) {
            Outcome.err(e)
        } catch (e: IllegalArgumentException) {
            Outcome.err(McpFailure.invalidParams(e.message ?: "invalid recipe"))
        }
    }

    private fun decodeStep(obj: JsonObject): Outcome<RecipeStep> {
        val id = obj.string("id") ?: return Outcome.err(McpFailure.invalidParams("step needs an id"))
        val title = obj.string("title") ?: id
        val dependsOn = obj.stringList("dependsOn")?.toSet() ?: emptySet()
        return when (obj.string("kind") ?: "tool") {
            "tool" -> {
                val tool =
                    obj.string("tool")
                        ?: return Outcome.err(McpFailure.invalidParams("tool step $id needs a tool name"))
                Outcome.ok(
                    ToolStep(
                        id = id,
                        title = title,
                        toolName = tool,
                        arguments = obj.obj("arguments") ?: JsonObject.EMPTY,
                        bindAs = obj.string("bindAs"),
                        condition = obj.string("condition"),
                        requiresApproval = obj.bool("requiresApproval") ?: false,
                        compensationTool = obj.string("compensationTool"),
                        compensationArguments = obj.obj("compensationArguments") ?: JsonObject.EMPTY,
                        continueOnError = obj.bool("continueOnError") ?: false,
                        dependsOn = dependsOn,
                    ),
                )
            }
            "forEach" -> {
                val body =
                    (obj.arr("body")?.items ?: emptyList()).map { item ->
                        val bodyObj =
                            item as? JsonObject
                                ?: return Outcome.err(McpFailure.invalidParams("loop body step must be an object"))
                        decodeStep(bodyObj).getOrThrow() as? ToolStep
                            ?: return Outcome.err(McpFailure.invalidParams("loop body steps must be tool steps"))
                    }
                Outcome.ok(
                    ForEachStep(
                        id = id,
                        title = title,
                        itemsTemplate =
                            obj.string("items")
                                ?: return Outcome.err(McpFailure.invalidParams("forEach step $id needs items")),
                        itemVariable = obj.string("itemVariable") ?: "item",
                        body = body,
                        maxIterations = obj.int("maxIterations") ?: 50,
                        condition = obj.string("condition"),
                        dependsOn = dependsOn,
                    ),
                )
            }
            "approvalGate" ->
                Outcome.ok(
                    ApprovalGateStep(
                        id = id,
                        title = title,
                        message = obj.string("message") ?: "Approve to continue",
                        dependsOn = dependsOn,
                    ),
                )
            else -> Outcome.err(McpFailure.invalidParams("unknown step kind '${obj.string("kind")}'"))
        }
    }
}

/** Decodes the schema JSON this package emits back into [Schema] values. */
object SchemaCodec {
    fun decode(json: JsonObject): Schema {
        json.string("\$ref")?.let { ref ->
            val name = ref.removePrefix("#/\$defs/")
            return RefSchema(name)
        }
        json["const"]?.let { return ConstSchema(it) }
        json.arr("enum")?.let { return EnumSchema(it.items) }
        json.arr("allOf")?.let { arr ->
            return AllOfSchema(arr.items.map { decode(it as JsonObject) })
        }
        json.arr("anyOf")?.let { arr ->
            val parts = arr.items.map { decode(it as JsonObject) }
            val nonNull = parts.filterNot { it is ConstSchema }
            val hasNull = arr.items.any { (it as? JsonObject)?.string("type") == "null" }
            return if (hasNull && nonNull.size == 1) {
                NullableSchema(nonNull.first())
            } else {
                AnyOfSchema(parts)
            }
        }
        json.arr("oneOf")?.let { arr ->
            return OneOfSchema(arr.items.map { decode(it as JsonObject) })
        }
        json.obj("not")?.let { return NotSchema(decode(it)) }
        return when (json.string("type")) {
            "string" ->
                StringSchema(
                    minLength = json.int("minLength"),
                    maxLength = json.int("maxLength"),
                    pattern = json.string("pattern"),
                    format = json.string("format"),
                    enumValues = json.stringList("enum"),
                    default = json.string("default"),
                    description = json.string("description"),
                )
            "integer", "number" ->
                NumberSchema(
                    integer = json.string("type") == "integer",
                    minimum = json.number("minimum"),
                    maximum = json.number("maximum"),
                    exclusiveMinimum = json.number("exclusiveMinimum"),
                    exclusiveMaximum = json.number("exclusiveMaximum"),
                    multipleOf = json.number("multipleOf"),
                    default = json.number("default"),
                    description = json.string("description"),
                )
            "boolean" -> BooleanSchema(json.bool("default"), json.string("description"))
            "array" ->
                ArraySchema(
                    items = json.obj("items")?.let { decode(it) } ?: AnySchema,
                    minItems = json.int("minItems"),
                    maxItems = json.int("maxItems"),
                    uniqueItems = json.bool("uniqueItems") ?: false,
                    description = json.string("description"),
                )
            "object" ->
                ObjectSchema(
                    properties =
                        (json.obj("properties")?.fields ?: emptyMap())
                            .mapValues { decode(it.value as JsonObject) },
                    required = json.stringList("required")?.toSet() ?: emptySet(),
                    additionalProperties = json.bool("additionalProperties") ?: false,
                    description = json.string("description"),
                )
            else -> AnySchema
        }
    }
}

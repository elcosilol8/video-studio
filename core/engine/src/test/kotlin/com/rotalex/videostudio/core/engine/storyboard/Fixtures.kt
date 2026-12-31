package com.rotalex.videostudio.core.engine.storyboard

/** Shared deterministic fixtures for storyboard tests. */
object Fixtures {
    val sampleScriptText: String =
        """
        Title: La cocina de Ana
        Author: Jessica
        Draft date: 2026-12-30

        INT. COCINA - DÍA

        ANA entra con una caja. Deja la caja sobre la mesa.

        ANA
        ¿Sabías que el error más común es guardar todo para después?

        NARRADOR (V.O.)
        Nadie te dice esto, pero el problema no es la falta de tiempo.

        INT. COCINA - CONTINUO

        LUIS mira la caja. ANA abre la caja y saca una libreta roja.

        LUIS
        ¿Y eso qué es?

        ANA
        La verdad es que es mi lista. Empiezo hoy, en sesenta segundos.

        EXT. CALLE - ATARDECER

        Ana camina decidida. El sol baja entre los edificios.

        NARRADOR (V.O.)
        Hazlo ahora. Suscríbete y guarda este video para mañana.

        > CORTE A NEGRO:
        """.trimIndent()

    fun sampleScript(): Script = ScriptParser.parse(sampleScriptText).script

    fun sampleBreakdown(): ScriptBreakdown = BeatBreakdown.breakdownScript(sampleScript())

    fun sampleShots(): ShotList = ShotListGenerator.generate(sampleScript(), sampleBreakdown())

    fun scene(
        number: Int,
        location: String = "COCINA",
        kind: SceneHeadingKind = SceneHeadingKind.INT,
        time: TimeOfDay = TimeOfDay.DAY,
        elements: List<ScriptElement> = emptyList(),
    ): Scene =
        Scene(
            number = number,
            heading =
                SceneHeading(
                    kind,
                    location,
                    time,
                    "${kind.label} $location - ${time.label}",
                ),
            elements = elements,
        )

    fun dialogue(
        character: String,
        text: String,
    ): ScriptElement = ScriptElement(ElementKind.DIALOGUE, text, character)

    fun action(text: String): ScriptElement = ScriptElement(ElementKind.ACTION, text)

    fun shot(
        id: String = "sc001-s01",
        sceneNumber: Int = 1,
        index: Int = 1,
        size: ShotSize = ShotSize.MEDIUM,
        duration: Double = 3.0,
        subject: String = "ANA",
        dialogue: String = "",
        location: String = "COCINA",
        direction: ScreenDirection = ScreenDirection.UNKNOWN,
        lensMm: Int = 35,
        movement: CameraMovement = CameraMovement.STATIC,
        characters: List<String> = listOf("ANA"),
    ): Shot =
        Shot(
            id = id,
            sceneNumber = sceneNumber,
            indexInScene = index,
            size = size,
            movement = movement,
            lensMm = lensMm,
            durationSeconds = duration,
            subject = subject,
            description = "test shot",
            dialogueText = dialogue,
            characters = characters,
            direction = direction,
            locationKey = location,
        )
}

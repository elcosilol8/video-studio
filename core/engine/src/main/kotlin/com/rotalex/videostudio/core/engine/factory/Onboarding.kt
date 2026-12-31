package com.rotalex.videostudio.core.engine.factory

enum class OnboardingStepKind {
    CREATE_ACCOUNT,
    VERIFY_EMAIL,
    SET_BRAND_KIT,
    INSTALL_TEMPLATES,
    CREATE_FIRST_PROJECT,
    CREATE_FIRST_VIDEO,
    RENDER_FIRST_VIDEO,
    INVITE_TEAMMATE,
    CONNECT_CHANNEL,
    SET_UP_BILLING,
    CREATE_API_KEY,
    PUBLISH_FIRST_VIDEO,
}

data class OnboardingStep(
    val kind: OnboardingStepKind,
    val title: String,
    val description: String,
    val required: Boolean,
    val estimatedMinutes: Int,
)

object OnboardingPlan {
    fun stepsFor(
        kind: AccountKind,
        planTier: PlanTier,
    ): List<OnboardingStep> {
        val steps =
            mutableListOf(
                OnboardingStep(
                    OnboardingStepKind.CREATE_ACCOUNT,
                    "Crear la cuenta",
                    "Nombre, tipo de cuenta y plan.",
                    true,
                    1,
                ),
                OnboardingStep(
                    OnboardingStepKind.VERIFY_EMAIL,
                    "Verificar el email",
                    "Confirmar la dirección del propietario.",
                    true,
                    1,
                ),
                OnboardingStep(
                    OnboardingStepKind.SET_BRAND_KIT,
                    "Definir la marca",
                    "Colores, tipografía y logo por defecto.",
                    false,
                    5,
                ),
                OnboardingStep(
                    OnboardingStepKind.INSTALL_TEMPLATES,
                    "Instalar plantillas",
                    "Plantillas iniciales listas para usar.",
                    false,
                    1,
                ),
                OnboardingStep(
                    OnboardingStepKind.CREATE_FIRST_PROJECT,
                    "Primer proyecto",
                    "Agrupar los videos de una serie o campaña.",
                    true,
                    2,
                ),
                OnboardingStep(
                    OnboardingStepKind.CREATE_FIRST_VIDEO,
                    "Primer video",
                    "Desde una plantilla o desde cero.",
                    true,
                    5,
                ),
                OnboardingStep(
                    OnboardingStepKind.RENDER_FIRST_VIDEO,
                    "Renderizar",
                    "Generar el primer MP4.",
                    true,
                    2,
                ),
                OnboardingStep(
                    OnboardingStepKind.PUBLISH_FIRST_VIDEO,
                    "Publicar",
                    "Compartir el primer video.",
                    false,
                    2,
                ),
            )
        if (kind == AccountKind.TEAM || kind == AccountKind.AGENCY) {
            steps +=
                OnboardingStep(
                    OnboardingStepKind.INVITE_TEAMMATE,
                    "Invitar al equipo",
                    "Sumar colaboradores con roles.",
                    false,
                    3,
                )
        }
        if (planTier != PlanTier.FREE) {
            steps +=
                OnboardingStep(
                    OnboardingStepKind.SET_UP_BILLING,
                    "Configurar facturación",
                    "Método de pago y datos fiscales.",
                    true,
                    3,
                )
        }
        if (PlanFeature.API_ACCESS.includedIn(planTier)) {
            steps +=
                OnboardingStep(
                    OnboardingStepKind.CREATE_API_KEY,
                    "Crear API key",
                    "Para CLI, MCP y automatizaciones.",
                    false,
                    2,
                )
        }
        return steps
    }
}

data class OnboardingProgress(
    val accountId: String,
    val completedSteps: Set<OnboardingStepKind> = emptySet(),
    val skippedSteps: Set<OnboardingStepKind> = emptySet(),
    val startedAtEpochSec: Long,
    val completedAtEpochSec: Long? = null,
) {
    fun complete(
        step: OnboardingStepKind,
        nowEpochSec: Long,
    ): OnboardingProgress =
        copy(
            completedSteps = completedSteps + step,
            skippedSteps = skippedSteps - step,
        )

    fun skip(step: OnboardingStepKind): OnboardingProgress = copy(skippedSteps = skippedSteps + step)

    fun fraction(plan: List<OnboardingStep>): Double {
        if (plan.isEmpty()) return 1.0
        val done =
            plan.count {
                it.kind in completedSteps || it.kind in skippedSteps
            }
        return done.toDouble() / plan.size
    }

    fun nextStep(plan: List<OnboardingStep>): OnboardingStep? =
        plan.firstOrNull {
            it.kind !in completedSteps && it.kind !in skippedSteps
        }

    fun isComplete(plan: List<OnboardingStep>): Boolean = plan.filter { it.required }.all { it.kind in completedSteps }

    fun remainingMinutes(plan: List<OnboardingStep>): Int =
        plan
            .filter {
                it.kind !in completedSteps && it.kind !in skippedSteps
            }.sumOf { it.estimatedMinutes }
}

/** Default folder/tag scaffolding per account kind, applied at creation. */
object AccountScaffolding {
    data class Scaffold(
        val folders: List<String>,
        val projects: List<Pair<String, ProjectKind>>,
        val tags: List<String>,
    )

    fun forKind(kind: AccountKind): Scaffold =
        when (kind) {
            AccountKind.PERSONAL ->
                Scaffold(
                    folders = listOf("Ideas", "En curso", "Publicados"),
                    projects = listOf("Mi serie" to ProjectKind.SOCIAL_SERIES),
                    tags = listOf("idea", "borrador", "listo", "publicado"),
                )
            AccountKind.TEAM ->
                Scaffold(
                    folders = listOf("Campañas", "Contenido", "Archivo"),
                    projects = listOf("Campaña principal" to ProjectKind.AD_CAMPAIGN),
                    tags = listOf("campaña", "orgánico", "revisión", "aprobado"),
                )
            AccountKind.AGENCY ->
                Scaffold(
                    folders = listOf("Clientes", "Plantillas", "Archivo"),
                    projects = listOf("Cliente demo" to ProjectKind.CLIENT_WORK),
                    tags = listOf("cliente", "interno", "entregado", "facturable"),
                )
            AccountKind.CLIENT ->
                Scaffold(
                    folders = listOf("Entregas", "Referencias"),
                    projects = listOf("Entregas" to ProjectKind.CLIENT_WORK),
                    tags = listOf("entrega", "feedback", "aprobado"),
                )
            AccountKind.INTERNAL ->
                Scaffold(
                    folders = listOf("Experimentos", "Demos", "Archivo"),
                    projects = listOf("Laboratorio" to ProjectKind.OTHER),
                    tags = listOf("experimento", "demo", "interno"),
                )
        }

    fun apply(
        catalog: CatalogRepository,
        service: CatalogService,
        accountId: String,
        actorUserId: String,
        kind: AccountKind,
        ids: IdFactory,
        nowEpochSec: Long,
    ): List<Project> {
        val scaffold = forKind(kind)
        for (folderName in scaffold.folders) {
            catalog.saveFolder(
                Folder(
                    id = ids.next(IdKind.FOLDER),
                    accountId = accountId,
                    name = folderName,
                    createdAtEpochSec = nowEpochSec,
                ),
            )
        }
        return scaffold.projects.map { (name, projectKind) ->
            service.createProject(
                accountId,
                actorUserId,
                name,
                projectKind,
                tags = scaffold.tags.toSet(),
                nowEpochSec = nowEpochSec,
            )
        }
    }
}

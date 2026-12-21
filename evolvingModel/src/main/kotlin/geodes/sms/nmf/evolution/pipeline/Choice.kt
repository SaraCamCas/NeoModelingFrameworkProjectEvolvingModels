package geodes.sms.nmf.evolution.pipeline

enum class Choice {
    APPLY,
    APPLY_WITH_DEFAULT,
    CREATE_TARGETS,     // référence obligatoire : créer une cible (valeurs par défaut) pour chaque source
    LINK_TO_EXISTING,   // référence obligatoire : relier à une instance existante ; Decision.value = son identifiant
    REJECT
}
# Plan : gestion des références dans la migration (module `evolvingModel`)

Ce plan est contractuel : on ne s'en écarte pas sans le modifier ici, avec l'accord de l'utilisateur.

## 0. Protocole de travail

1. Une étape = un objectif, une liste de fichiers, du code, des tests, un critère de fin.
2. Pour chaque étape, Claude **montre le code dans la discussion** (extraits complets, prêts à copier-coller, avec le nom du fichier) et l'écrit dans le dépôt au fil de l'exécution (plan validé par l'utilisateur le 2026-12-11). L'utilisateur vérifie dans la discussion et peut demander une correction à tout moment.
3. Chaque étape finit par ses tests. Les tests sans base (`SnapshotDiffTest`) tournent toujours. Les tests avec Neo4j + APOC sont signalés comme tels. Si un test n'a pas pu tourner, on le dit.
4. Pas de commit sans demande explicite. Le relecteur (`core:relecteur`) est lancé **une seule fois, à la toute fin** de l'implémentation, jamais entre les étapes ni les phases.
5. Chaque phase **rejette explicitement** ce que les phases suivantes géreront (étape `REJECTED` avec une note), jamais en silence.

## 1. Principes de conception

- **Conformité stricte** entre métamodèle et modèle : si une modification ne peut pas être appliquée sans laisser le modèle non conforme, ou sans inventer des données, elle est `REJECTED` (cassante). La raison et les nombres concernés sont affichés.
- **Perte de données acceptable seulement avec validation** : `NEEDS_DECISION` avec les choix `APPLY` / `REJECT`, et le nombre de nœuds perdus affiché.
- **Réparation proposée** quand une donnée par défaut est possible (comme pour un attribut obligatoire) : l'utilisateur choisit selon l'état du modèle.
- **Une arête d'instance** = relation de type *nom de la référence*, propriété `containment`. On filtre toujours sur le **label de départ** (classe propriétaire et sous-classes) pour éviter les collisions de noms. Pour le label d'arrivée, on filtre selon l'étape (cible et sous-classes).
- **Opposé** : stocké en deux arêtes miroirs (A : x→y et B : y→x). Retirer un opposé ne change aucune arête (elles restent conformes). Ajouter un opposé exige que les deux ensembles d'arêtes soient miroirs.
- **Style** : du code facile à expliquer. Des **classes** plutôt que des fichiers de fonctions, mais peu : une classe par responsabilité (`MetamodelValidator`, `ModelGraph`, et une seule classe pour la migration des références au lieu d'une par opération). Pas de classe ajoutée pour une seule fonction.
- **Code** : tout dans `evolvingModel`. Pas de nouvelle API dans `neo4j-io`.
  - **Règle (décision de l'utilisateur) : les écritures passent par l'API NeoMF chaque fois qu'elle suffit** (`removeOutRef`, `createOutRef`, `removeChild` avec cascade de containment).
  - Cypher/APOC dans `ModelGraph` seulement pour : les lectures qui comptent ou parcourent (l'API n'a pas d'agrégat) et ce que l'API ne sait pas faire (renommer le type d'une relation **containment**, changer la propriété `containment` d'une arête).
  - Les écritures par l'API sont journalisées par le `ChangeLog` ; celles en Cypher ne le sont pas.
  - Après une écriture Cypher : `db.saveChanges()` avant, `db.clearCache()` après.

## 2. Règles de décision par opération

| Opération sur le métamodèle | Verdict | Condition |
|---|---|---|
| Renommer une référence | SAFE | aucune arête de même type n'existe déjà depuis ces labels ; sinon REJECTED (collision) |
| Supprimer, non containment | SAFE si 0 arête, sinon NEEDS_DECISION [APPLY, REJECT] | arêtes de A supprimées ; arêtes de l'opposé conservées |
| Supprimer, containment | NEEDS_DECISION [APPLY, REJECT] | affiche le nombre de nœuds du sous-arbre ; REJECTED si la suppression viole un `lowerBound` ailleurs (analyse de cascade) |
| Créer, `lowerBound = 0` | SAFE | |
| Créer, `lowerBound ≥ 1`, 0 instance | SAFE | |
| Créer, `lowerBound ≥ 1`, instances | NEEDS_DECISION [CREATE_TARGETS, LINK_TO_EXISTING, REJECT] | CREATE_TARGETS : une nouvelle cible par source, attributs obligatoires de la cible remplis avec une valeur par défaut. Interdit si la cible a elle-même une référence obligatoire ou est abstraite. LINK_TO_EXISTING : seulement si la cible a des instances |
| Relâcher une borne | SAFE | `lowerBound` plus bas, `upperBound` plus haut ou `-1` |
| Resserrer `upperBound` (ex. `1..*` → `1..1`) | REJECTED si ≥ 1 nœud dépasse la nouvelle borne ; sinon SAFE | message : changement cassant, l'intégrité ne peut pas être préservée |
| Relever `lowerBound` | SAFE si aucun nœud en dessous ; sinon même décision que « Créer, `lowerBound ≥ 1` » | |
| Changer la cible | SAFE si élargissement (nouvelle cible = super-classe) ou si toutes les arêtes pointent déjà vers des labels valides ; sinon NEEDS_DECISION [APPLY (supprime les arêtes invalides, et leurs sous-arbres si containment), REJECT] | REJECTED si la suppression viole un `lowerBound` |
| `containment` false → true | SAFE si chaque cible a au plus un conteneur et qu'il n'y a pas de cycle ; sinon REJECTED | |
| `containment` true → false | SAFE avec avertissement au rapport | les futures suppressions ne cascaderont plus |
| Ajouter ou changer un opposé | SAFE si le miroir est réalisable (bornes de l'opposé respectées) ; sinon REJECTED | crée les arêtes miroirs manquantes |
| Retirer un opposé | SAFE | |
| Déplacer vers une autre classe | REJECTED | non supporté |
| Supprimer une classe | voir phase 8 | chantier à part |

Validité du métamodèle `after` (vérifiée avant tout, étapes `REJECTED` sinon) :

- Une référence sans cible (cible supprimée).
- Opposé non symétrique.
- Cible de A différente de la classe propriétaire de son opposé B.
- Deux références opposées toutes les deux en containment.
- `lowerBound > upperBound` ou `upperBound = 0`.
- Deux références de même nom dans une classe et ses super-classes.

## 3. Phases

État : **toutes les phases (0 à 9) sont écrites**. Tests sans base verts (`SnapshotDiffTest`, `ReferenceDiffTest`, `ReferenceFoundationsTest`, `MetamodelValidatorTest`, 9 tests `diff` de `ReferenceMigrationTest`). **Rien de ce qui touche Neo4j n'a encore tourné** (base injoignable pendant l'écriture) : `ReferenceMigrationTest` (7 tests avec base) et les ~70 cas du banc d'essai `RefLab` (voir phase 9) sont la preuve à faire.

Lancer Gradle : JDK 11 (`$env:JAVA_HOME = "$HOME\.jdks\temurin-11.0.32.1"`) ; Gradle 7.6 ne démarre pas sur le JDK 21 par défaut.

### Phase 0 — Fondations (aucun changement de comportement)

- **0.1 Snapshot :** ajouter `opposite: Long?` à `ReferenceSnap` ; écrire et lire le champ (`save`/`load`) en tolérant les anciens fichiers ; lire `eOpposite` dans `Metamodel.readSnapshot`. Lecture en **deux temps** : d'abord les propriétés de toutes les références, ensuite les relations. Recharger un nœud détache le contrôleur déjà chargé du même id, et deux références opposées d'une même classe se détacheraient mutuellement.
- **0.2 Validation :** classe `MetamodelValidator` (classes, attributs, références) qui contrôle `after` selon la section 2 ; `diff` ne retient que les problèmes nouveaux (`problemsSince`).
- **0.3 DSL et plan :**
  - `CreateOp` reçoit `upperBound`, `containment`, `opposite` avec des valeurs par défaut (compatible avec l'attribut).
  - `UpdateOp` utilise les propriétés `lowerBound`, `upperBound`, `containment`, `eReferenceType`, `eOpposite`.
  - `Step` reçoit un contexte de référence (labels de la cible, bornes, opposé, attributs obligatoires de la cible), pour que `PlanFile` reste autosuffisant.
  - `PlanFile` : colonnes ajoutées, aller-retour testé.
- **0.4 `ModelGraph` :** nouvelle classe dans `pipeline` ; ajouter la dépendance du driver Neo4j dans `evolvingModel/build.gradle` ; lecture seule d'abord (comptages) ; branchée dans `execute` et `migrate` par un paramètre avec valeur par défaut.
- **0.5 `Choice` :** ajouter `CREATE_TARGETS` et `LINK_TO_EXISTING` ; `Decision` peut porter l'id de la cible choisie.
- **Fin :** tout compile, tests existants verts, nouveau test d'aller-retour snapshot avec `opposite`.

### Phase 1 — Renommer *(écrite)*

`diff` : `ReferenceElem(RenameOp)` quand l'id est identique et le nom différent ; premier passage de `diff`, avant toute autre étape de référence. `assess` : collision. `apply` : API (`removeOutRef` + `createOutRef`) ; Cypher (`apoc.refactor.setType`) pour une référence containment. Un échange de noms entre deux références est refusé (leurs arêtes se mélangeraient).

### Phase 2 — Supprimer *(écrite)*

`diff` : étape placée **avant** les suppressions de classes ; ignorée si la classe propriétaire disparaît (phase 8). `assess` : comptages, sous-arbre, analyse de cascade (`brokenMandatory`). `apply` : suppression des arêtes (non containment) ou des sous-arbres (API objet).

### Phase 3 — Créer *(écrite)*

`diff` : après les attributs (les attributs obligatoires de la cible doivent exister). `CreateOp(type = classe cible, lower, upper, containment, opposite)` et un `RefContext` complet. `assess` : `lowerBound` 0 ou aucune instance : SAFE ; sinon `NEEDS_DECISION` `[CREATE_TARGETS, LINK_TO_EXISTING, REJECT]`, réduit selon ce qui est possible : `CREATE_TARGETS` interdit si la cible a une référence obligatoire (autre que l'opposée de `lowerBound ≤ 1`) ; `LINK_TO_EXISTING` interdit pour un containment et si l'opposée a un `upperBound` fini ; `REJECTED` si aucun des deux. `apply` : par l'API (`createChild` ou `createNode` + `createOutRef`, attributs obligatoires à leur valeur par défaut, arête miroir si opposée). Le flag `abstract` n'est pas lu : une cible abstraite n'est pas détectée.

### Phase 4 — Bornes *(écrite)*

`upperBound` resserré : `REJECTED` (« changement cassant ») si au moins un nœud dépasse, sinon SAFE ; relâché : SAFE. `lowerBound` relevé : même question que la création, pour les nœuds sous le nouveau minimum (`fill`). Les étapes d'une référence sont dans l'ordre cible, `upperBound`, `lowerBound`, containment, opposée ; chacune porte l'état de la référence après elle.

### Phase 5 — Changer la cible *(écrite)*

Compatibilité par `withSubClasses`. Toutes les arêtes valides : SAFE. Sinon `NEEDS_DECISION [APPLY, REJECT]` (suppression des arêtes invalides, et des sous-arbres si containment), `REJECTED` si la suppression casse un `lowerBound` (celui de la référence ou une référence obligatoire ailleurs). **Une référence qui a une opposée : `REJECTED` (non supporté).**

### Phase 6 — Containment *(écrite)*

false → true : `REJECTED` si une cible aurait deux conteneurs ou se contiendrait elle-même, sinon SAFE ; true → false : SAFE. `apply` en Cypher (`setContainment`) : l'API ne modifie pas la propriété d'une arête.

### Phase 7 — eOpposite *(écrite)*

Ajout ou changement : création, dans les deux sens, des arêtes miroirs manquantes (API), si les bornes des deux références le permettent, sinon `REJECTED`. Retrait : SAFE, les arêtes restent. Les arêtes miroirs qui devraient être des containment ne sont pas créées (`REJECTED`). Création d'une référence avec opposée : permise, les cibles créées reçoivent le miroir.

### Phase 8 — Suppression de classe *(écrite ; choix de conception à faire valider)*

Décisions prises faute de réponse contraire (à confirmer) :

- La suppression de classe est la **dernière** étape du plan : les références supprimées ou redéfinies et les attributs sont déjà migrés.
- Les instances de la classe sont supprimées avec leur sous-arbre de containment ; l'utilisateur décide (`APPLY` / `REJECT`) avec le décompte par label ; `REJECTED` si une référence obligatoire d'un nœud qui reste tomberait sous son minimum.
- Une référence qui pointe encore vers la classe supprimée, ou une sous-classe qui perd sa super-classe : signalé par la validation (`REJECTED`), le reste du plan continue.
- Une classe qui a des sous-classes n'est supprimée que si elles le sont aussi (une étape par classe).

### Phase 9 — Intégration *(écrite)*

- Banc d'essai **RefLab** (`evolvingModel/src/main/kotlin/RefLab.kt`, cas dans `RefLabCases.kt`) : menu interactif, un cas = état de départ MindMap + modification du métamodèle + réponses prévues + vérifications dans Neo4j. Lancer : `.\gradlew.bat :evolvingModel:refLab --console=plain -q`. Commandes : `N` (interactif), `s N` (réponses prévues + pauses pour regarder Neo4j Browser), `a N`, `a 3-7`, `a <groupe>`, `a all` (automatique, PASS/FAIL).
- Les mêmes cas tournent dans `RefLabTest` (dynamique, ignoré sans base).
- Groupes : Rename, Delete, Create, Bounds, Target, Containment, Opposite, Classes, Combinations (plusieurs modifications du métamodèle dans le même changement).

## 4. Limites connues et points à confirmer

- Le flag `abstract` n'est pas lu par `readSnapshot` : à vérifier s'il est stocké sur le nœud `EClass`.
- `apoc.refactor.setType` : à vérifier dans la version d'APOC installée ; sinon créer la nouvelle arête et supprimer l'ancienne.
- Écritures Cypher hors `Mapper` : non journalisées par le `ChangeLog`.
- Le cas `1..*` → `1..1` n'est refusé que s'il existe au moins un nœud en dépassement.
- Changer la cible d'une référence qui a une opposée : refusé.
- Création d'arêtes miroirs de containment : refusée.
- Une cible abstraite n'est pas détectée (`abstract` non lu) : `CREATE_TARGETS` peut créer une instance d'une classe abstraite.
- Plusieurs étapes de décision dans un même plan : les réponses sont données dans l'ordre des étapes (suppressions, puis renommages, puis attributs, puis références, puis suppressions de classes).
- **Jamais exécuté sur Neo4j** au moment de l'écriture : `relink`, `apoc.refactor.setType`, les requêtes Cypher de `ModelGraph`, la lecture de `eOpposite`, `createChild` suivi de `createOutRef` sur un nœud neuf.
- Un métamodèle incohérent (note `invalid metamodel`) : **rien n'est migré**, toutes les étapes sont rapportées REJECTED.
- Une opposée de type containment : `CREATE_TARGETS` et `LINK_TO_EXISTING` ne sont pas proposés (leur arête miroir devrait être un containment).
- Un renommage rejeté (collision) n'empêche pas les étapes suivantes de la même référence, qui utilisent le nouveau nom.
- Revue (relecteur) : corrigés après sa lecture : détection des cycles de containment, création avec arêtes déjà présentes, boucles `a → a`, comptage des références obligatoires (seulement les nœuds qui passent sous le minimum à cause de la suppression), validation des ids de `LINK_TO_EXISTING` avant toute écriture, métamodèle invalide qui arrête la migration.

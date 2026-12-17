# Contrat esup-dss-client / esup-signature — local-signing-v1

Ce document décrit le comportement courant du client. La fenêtre native se ferme après l’envoi réussi de `sign_response`. La finalisation et son résultat sont présentés par le web. Cette règle remplace les versions précédentes qui maintenaient la fenêtre ouverte jusqu’à `session_result`.

## Responsabilités et négociation

Esup-signature pilote le choix du poste et du mode, contrôle les autorisations, prépare les données DSS et enregistre les signatures. Esup-dss-client gère le support local, les certificats, le consentement, les secrets et les calculs cryptographiques. Le P12, son chemin et les secrets restent locaux. Le parcours local hors WSS reste indépendant.

Après `hello` / `authenticated`, envoyer dans les cinq secondes :

```json
{"type":"protocol_capabilities_request","correlationId":"negotiation-uuid","supportedExtensions":["local-signing-v1"]}
```

Réponse : `protocol_capabilities_response`, avec la même corrélation et `extensions: ["local-signing-v1"]`. La négociation est obligatoire à chaque connexion authentifiée. Aucune commande de signature avant confirmation ; aucun repli vers un ancien parcours. Une négociation tardive ou après démarrage d’une session est ignorée.

## Modes et ajout P12

`local_modes_request` porte une corrélation ; `local_modes_response` renvoie `inventoryId`, `canAddPkcs12` et `modes`. Chaque mode contient `modeId`, `kind`, `displayName`, `availability` (`AVAILABLE`, `REQUIRES_INTERACTION`, `UNAVAILABLE`). La découverte n’ouvre aucune fenêtre et ne demande aucun secret.

Les identifiants sont opaques et propres à l’association. Un inventaire ancien est accepté si le mode sélectionné existe encore et peut être revalidé. Aucun remplacement automatique. Les types incluent `PKCS12`, `JKS`, `OPENSC`, `WINDOWSKEYSTORE` selon le poste ; `kind` reste extensible. Les libellés sont affichés comme du texte. Une disponibilité favorable ne signifie pas que le support est déverrouillé.

`local_pkcs12_add_request` porte une corrélation et les deux échéances habituelles. Le client ouvre sa procédure locale et enregistre la référence au fichier. `local_pkcs12_add_response` renvoie uniquement la corrélation et le `modeId` ; relancer ensuite la découverte. L’ajout ne signe rien et nécessite une action explicite dans le web.

`local_pkcs12_add_cancel` porte sa propre corrélation et `targetCorrelationId`. Il reçoit `local_pkcs12_add_cancel_ack` avec ces deux identifiants. L’ajout annulé produit séparément `user_cancel` avec sa corrélation initiale ; son expiration produit `session_expired`, sans `sessionId`. Une configuration déjà enregistrée n’est pas supprimée. Une réponse locale tardive ne peut pas enregistrer un ajout annulé.

## Signature et consentement

`certificate_request` conserve ses champs documentaires et temporels et exige :

```json
{"selectedMode":{"inventoryId":"inventory-opaque-id","modeId":"mode-opaque-id"}}
```

Un seul `sessionId` désigne le lot ; les corrélations des demandes de certificat et de signature sont distinctes. Les groupes documentaires, fichiers, noms, ordres et SHA-256 sont identiques dans les deux demandes.

La vue locale persistante présente les documents, la provenance issue de l’association, les interactions nécessaires au support et le consentement explicite. Pour un P12 à certificat unique, la saisie du mot de passe puis un clic sur « Signer ce lot » suffisent. Pour plusieurs certificats, le choix et la confirmation du certificat restent explicites. Le secret n’est jamais rejoué automatiquement après une erreur.

Le certificat peut nécessiter un déverrouillage préalable. Le client conserve la connexion au support pendant la préparation DSS lorsque possible. Toute nouvelle authentification imposée par le pilote reste locale. Le consentement ne vaut que pour ce lot et ce certificat.

`certificate_response`, `sign_request`, `sign_response` conservent leurs formats : `certificate`, `certificateChain`, `encryptionAlgorithm`, `dataToSign`, `digestAlgo`, `signatureValue` ou `signatureValues` selon le cas.

Les signatures ne sont transmises que si tout le calcul cryptographique du lot réussit. En cas d’échec intermédiaire, aucune valeur partielle n’est transmise ; `failedIndex` est fourni lorsqu’il est connu. Les opérations matérielles déjà réalisées ne sont pas annulables rétroactivement.

La comparaison des métadonnées garantit leur cohérence entre demandes. Elle ne prouve pas la correspondance entre les documents annoncés et `dataToSign` : la préparation DSS reste sous la responsabilité du serveur.

## Fermeture locale et résultat serveur en arrière-plan

```text
Serveur                         Client
certificate_request ──────────> Vue locale, support, consentement
certificate_response <──────── Certificat retenu
Préparation DSS
sign_request ─────────────────> Calcul de toutes les signatures
                                Libération du support et des secrets
sign_response <─────────────── Envoi WebSocket
                                Fin effective de l’envoi : fermeture JavaFX
Finalisation / progression web  Attente silencieuse du résultat
session_result ───────────────> Validation, traitement en arrière-plan
session_result_ack <────────── Accusé, sans réouverture de la fenêtre
```

« Envoi réussi » signifie que le futur retourné par `WebSocket.sendText` s’est terminé normalement pour le message complet `sign_response`, après les messages précédemment en file. La simple mise en file ne suffit pas. Cette réussite n’est ni une confirmation de réception applicative par le serveur, ni un succès d’enregistrement des documents.

Le client reste connecté en arrière-plan. Il traite et acquitte `session_result` pour les quatre statuts, sans rouvrir de fenêtre :

| Statut | `finalizedIndexes` pour N signatures |
|---|---|
| `SUCCEEDED` | Tous les index de 0 à N−1 |
| `PARTIALLY_SUCCEEDED` | Sous-ensemble non vide et incomplet |
| `FAILED` | Liste vide |
| `CANCELLED` | Liste vide |

Les index sont entiers, strictement croissants, sans doublons, dans les bornes du lot. Une annulation ayant enregistré certains groupes donne `PARTIALLY_SUCCEEDED`.

Un résultat invalide est refusé avec `protocol.invalid`, sans ACK de succès ni réouverture de fenêtre après l’envoi réussi. Un doublon valide reçoit de nouveau son ACK, sans répéter les effets locaux. L’ACK ne conditionne pas la validité des documents enregistrés.

Esup-signature doit afficher seul la progression d’enregistrement et le résultat final, y compris les erreurs, succès partiels et annulations. La fermeture native ne doit jamais être interprétée comme « documents enregistrés » et ne déclenche aucun nouveau calcul. Aucun nouveau message WSS n’est nécessaire.

L’exclusivité du poste reste conservée jusqu’au résultat du parcours, à son abandon ou au délai maximal ; fermer la fenêtre ne rend pas immédiatement le poste disponible pour une autre session. Le support cryptographique est déjà libéré. Une seconde session reçoit `client.busy`. La libération du poste attend également la fin du callback JavaFX de fermeture.

## Progression, délais et coupures

`workflow_progress` conserve les phases `documents_review`, `certificate_selection`, `unlocking`, `ready_to_sign`, `signing`. Elles sont informatives et ne prolongent aucun délai. `sign_progress` compte les signatures cryptographiques calculées, pas les documents enregistrés.

Les demandes de certificat, de signature et d’ajout portent `serverTimeEpochMs` et `deadlineEpochMs`, avec une durée maximale de 300 secondes. Le client utilise une horloge monotone. L’attente de `sign_request` après le certificat et celle du résultat après `sign_response` sont également bornées à 300 secondes. Le serveur applique ses propres délais de négociation (5 s) et de découverte (10 s).

Après envoi réussi, une échéance du résultat ou une déconnexion ne réouvre pas la fenêtre : le résultat reste inconnu et doit être vérifié dans le web. Aucune nouvelle signature, aucune retransmission spontanée de certificat ou de signature. Un résultat tardif valide peut encore être acquitté pendant 15 minutes pour une session ayant atteint l’attente du résultat, sans interaction locale.

Si l’envoi échoue avant sa réussite effective, le client ne simule pas la fermeture normale : il abandonne la session, libère les ressources et peut présenter localement un résultat inconnu. Le serveur doit aussi présenter l’incertitude si la connexion ne permet pas de confirmer l’état du traitement.

`cancel_session` reste idempotent : il empêche les actes cryptographiques encore annulables ; après entrée dans l’attente du résultat, il ne transforme pas des signatures déjà calculées en échec. Le résultat serveur fait autorité. Une annulation locale retourne `user_cancel`. Un appel matériel non interruptible peut finir tardivement, sans poursuivre un lot abandonné.

## Déduplication, limites et erreurs

La clé de déduplication est l’association et le `correlationId`, unique tous types de commandes confondus. Même corrélation et même contenu : aucune réexécution ; attente de l’exécution initiale ou renvoi de sa réponse. Même corrélation et contenu différent : `command.replay_conflict`, sans interrompre l’opération initiale. Le serveur traite ce conflit séparément des erreurs terminales ordinaires.

Les réponses et marqueurs sont conservés 15 minutes après terminaison, dans le processus actif. Le journal est borné à 1024 commandes ; saturation : `client.busy`. Les commandes actives ne sont pas évincées. Ces garanties ne survivent pas au redémarrage du client. Une session interrompue ne reprend pas par rejeu après reconnexion.

Limite symétrique : 2 Mio de JSON UTF-8 par message complet, Base64 compris. La fragmentation WebSocket de transport reste acceptée et contrôlée pendant l’accumulation ; aucun découpage applicatif implicite. Les propriétés dupliquées et les identifiants ou timestamps incorrects sont refusés. `sessionId` absent ou explicitement nul est accepté pour les commandes indépendantes d’une session, telles que la découverte. Les envois sont sérialisés.

Les erreurs structurées incluent `protocol.invalid`, `protocol.unsupported`, `session.invalid`, `documents.mismatch`, `mode.unknown`, `mode.unavailable`, `client.busy`, `command.replay_conflict` et les codes métier existants lorsqu’ils conviennent. Aucun PIN, mot de passe, contenu de document ou texte technique arbitraire n’est transmis comme détail d’erreur.

## Validation

**154 tests ciblés réussis**, aucune erreur ni test ignoré, sous JavaFX/Xvfb.

Les tests JavaFX utilisent le service WSS, `InternalAPI`, les flows et des fichiers PKCS12 générés localement. Ils vérifient notamment : envoi retardé puis réussi, fermeture avant le résultat serveur, résultats négatifs ou partiels sans réouverture, coupure après envoi, résultat tardif, erreurs de nettoyage, corrélations dupliquées, lot de deux signatures avec une seule saisie et un clic P12, et refus de poursuivre sans consentement au certificat en cas de choix multiple.

Les essais conjoints avec esup-signature et le client redémarré restent nécessaires pour valider cette nouvelle règle de fermeture en environnement réel.


## Inventaire des surfaces JavaFX

Les vues FXML utilisent la feuille `styles/esupdssclient.css` via les scènes de
`StandaloneUIDisplay` : `about`, `api-selection`, `configure-keystore`,
`key-selection`, `local-signing`, `manage-keystores`, `message`,
`message-no-button`, `password-input`, `pkcs11-params`, `preferences`,
`product-selection`, `provide-feedback`, `save-keystore`, `store-result` et
`unsupported-product`.

Les surfaces construites en Java sont les fenêtres de `StandaloneUIDisplay`
(dont les confirmations documentaires et interactions intégrées),
`DssClientPromptWindow`, `SystrayFallbackWindow` et les dialogues de
`DssClientSetupDialog` (associations, saisie du lien, confirmations de révocation
et de dissociation). Toutes chargent déjà la feuille commune. Les deux alertes
du preloader la chargent désormais aussi. Le splash illustré conserve son fond
blanc et sa présentation propre.

Les boutons communs sont plus compacts ; les zones de texte retrouvent un fond
clair. Les cartes d'association réutilisent `wss-document-card`, sans style inline
qui masquerait leur fond et leur bordure. Les styles locaux du code d'approbation,
du lien d'association et des indicateurs de connexion restent nécessaires à leur
lisibilité. Les bordures de focus communes sont conservées.

La vue locale conserve ses identifiants, ses contrôles de validation et ses actions.
Les empreintes sont présentées par blocs de quatre, sur une seule ligne avec défilement horizontal ; la copie
retire uniquement les séparateurs ajoutés à la présentation. Le délai utilise une
clé dédiée pour ne pas modifier les autres utilisateurs du libellé en secondes.
Aucun stepper client ni état supplémentaire n'est ajouté.

### Vérification et limites

- Capture JavaFX examinée : signature locale avec deux documents, nom long et
  erreur PIN (`target/wss-captures/local-compact.png`).
- Tests : parcours locaux, copie des empreintes, délai normal / sous une minute /
  expiré / absent, focus, accessibilité, traductions et splash.
- Les 16 FXML sont analysables en XML et leurs clés de texte existent dans le
  bundle par défaut. Le chargement JavaFX effectif est exercé par les tests pour
  la signature locale et les préférences ; ce contrôle statique ne remplace pas
  l'ouverture de toutes les autres vues.
- Sans inspection visuelle individuelle : les 15 autres vues FXML, les
  confirmations documentaires de StandaloneUIDisplay, DssClientPromptWindow,
  les dialogues DssClientSetupDialog, SystrayFallbackWindow et les alertes de
  démarrage. Le délai sous une minute est vérifié automatiquement et sur la capture locale.
- Le FileChooser natif conserve le thème et les limites du système ; la CSS
  JavaFX ne personnalise ni son contenu ni les décorations natives des fenêtres.

La retouche suivante rapproche la vue locale de la référence : fond blanc,
cartes lavande (#f3f2fd), bordures gris violet (#cdd0e3), délai en pastille
bleue (#dce4ff), titre et délai alignés, PIN sous les documents et actions en bas.

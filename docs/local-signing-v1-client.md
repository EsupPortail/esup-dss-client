# Compte rendu pour esup-signature — local-signing-v1

L’extension `local-signing-v1` est implémentée côté esup-dss-client. **Ce contrat est obligatoire en WSS : sans négociation de cette extension, les commandes de signature sont refusées avec `protocol.unsupported`. Aucun repli vers le parcours WSS historique.** Le parcours local hors WSS reste disponible. Aucun changement de format des configurations locales ni migration n’est nécessaire.

## Messages pris en charge

Après `authenticated`, envoyer `protocol_capabilities_request` avec `correlationId` et `supportedExtensions: ["local-signing-v1"]`, dans les cinq secondes. Le client répond `protocol_capabilities_response` avec les extensions acceptées. Une négociation tardive ou après démarrage d’un parcours est ignorée. La négociation est renouvelée à chaque connexion authentifiée. Côté web, une absence de réponse ou une extension absente doit produire une incompatibilité explicite, sans basculement vers un ancien parcours.

- `local_modes_request` → `local_modes_response` : inventaire non interactif, `inventoryId`, `canAddPkcs12`, `modes`.
- `local_pkcs12_add_request` → `local_pkcs12_add_response` : ajout local persistant ; transmettre les deux champs temporels habituels. Réponse contenant uniquement `modeId` et la corrélation.
- `local_pkcs12_add_cancel` : doit comporter **son propre `correlationId`** et `targetCorrelationId`. Réponse **`local_pkcs12_add_cancel_ack`**, reprenant ces deux champs. L’opération d’ajout annulée produit séparément `user_cancel` avec sa corrélation initiale. À expiration, elle produit `session_expired` sans `sessionId`.
- `certificate_request` : exige toujours `selectedMode: {inventoryId, modeId}`. Un inventaire ancien reste accepté si le mode peut être revalidé. Aucun remplacement par un autre mode.
- `certificate_response`, `sign_request`, `sign_response`, `sign_progress`, `cancel_session` : formats existants conservés, avec contrôle du lot et de la session.
- `session_result` → `session_result_ack` : résultat serveur obligatoire pour terminer normalement le nouveau parcours.

Les types de modes actuels incluent `PKCS12`, `JKS`, `OPENSC` et `WINDOWSKEYSTORE` selon le poste. Le serveur doit traiter `kind` comme extensible. Les P12/JKS sont présentés sous des libellés génériques traduits, sans chemin ni nom de fichier. Les identifiants sont dérivés par HMAC avec le secret de l’association ; une autre association obtient d’autres identifiants. Le changement de chemin ou de type d’un magasin change son identifiant ; la disponibilité et la version d’OpenSC ne changent pas le sien.

L’ajout utilise la configuration locale existante, restreinte à PKCS12, puis enregistre la référence au fichier. Le mot de passe est demandé lors de son utilisation pour signer. Le fichier et les secrets restent locaux. Après ajout, relancer la découverte. L’ajout et la signature utilisent le même verrou entre toutes les associations du processus.

## Fenêtre et progression

La vue FXML `local-signing.fxml` reste montée pendant toute la session. Les documents et la provenance sont consultables pendant le déverrouillage, le choix du certificat et la finalisation. Le PIN/mot de passe et ses erreurs sont saisis directement dans cette vue ; les éventuelles nouvelles demandes du pilote y restent intégrées.

L’accès au support et le choix du certificat précèdent le consentement final. Une fois le certificat prêt, **« Signer ce lot »** autorise exclusivement le lot et le certificat présentés. `certificate_response` est envoyé seulement après ce clic ; la préparation DSS et les messages WSS conservent leurs formats. Aucun bouton « Suivant / Retour » ne participe au parcours. La sélection conserve l’affichage détaillé existant des certificats (identité, émetteur, usages, validité, indicateurs et ouverture du certificat).

Le certificat visible après sélection est une représentation publique sans référence à une clé privée logicielle. La progression et les erreurs sont affichées sur place. Les résultats `FAILED`, `PARTIALLY_SUCCEEDED` ou inconnus conservent les documents et permettent une fermeture manuelle. Pendant la finalisation, la fenêtre reste ouverte jusqu’au résultat serveur ; seul `SUCCEEDED` entraîne sa fermeture automatique. Le parcours local hors WSS utilise ses vues et ses boutons habituels.

Phases émises : `documents_review`, `certificate_selection`, `unlocking`, `ready_to_sign`, `signing`. Elles sont informatives et ne prolongent aucun délai ; leur ordre dépend du support. `sign_progress` compte seulement les signatures cryptographiques.

Après calcul de tout le lot, les connexions au support sont fermées avant l’envoi de `sign_response`. La fenêtre affiche la finalisation sans conserver le support déverrouillé. Un échec au milieu d’un lot ne transmet aucune signature partielle ; `failedIndex` est conservé lorsqu’il est disponible.

## Délais et résultats

Les demandes de certificat, de signature et d’ajout acceptent une durée maximale de 300 secondes, portée par `serverTimeEpochMs` et `deadlineEpochMs`. Le décompte local est monotone. Le délai de signature est compté depuis la réception, même si son exécution attend le traitement précédent.

L’attente de `sign_request` après le certificat et celle de `session_result` après la signature sont également bornées à 300 secondes. Ces attentes n’affichent pas le compte à rebours d’une ancienne demande. Le serveur doit appliquer ses propres délais de négociation (5 s) et de découverte (10 s) et ignorer une réponse devenue obsolète.

`finalizedIndexes` contient des entiers strictement croissants entre zéro et N−1 : tous pour `SUCCEEDED`, un sous-ensemble non vide et incomplet pour `PARTIALLY_SUCCEEDED`, aucun pour `FAILED` ou `CANCELLED`. Un résultat invalide laisse un état non confirmé. Seul `SUCCEEDED` ferme automatiquement la fenêtre ; les autres résultats donnent un état consultable puis une fermeture manuelle.

Après perte de connexion ou dépassement du délai de résultat : aucun nouvel acte cryptographique, aucun rejeu spontané, affichage « résultat inconnu, vérifier dans le web ». Le verrou est libéré après nettoyage, même si ce message reste affiché. Pendant 15 minutes, un résultat serveur tardif valide peut encore être acquitté pour une session ayant atteint l’attente de finalisation. Il ne relance jamais une signature et ne remplace pas l’interface d’une autre session active, quelle que soit son association.

Une annulation reçue après entrée en finalisation ne transforme pas le résultat en échec : le résultat serveur reste attendu. Les appels matériels déjà engagés ne sont pas forcément interruptibles ; leur retour ne poursuit pas un lot abandonné.

## Déduplication et limites

Les corrélations sont uniques par association, tous types confondus. Même corrélation et même contenu : aucune réexécution ; attente de l’exécution initiale ou renvoi de sa réponse. Même corrélation et contenu différent : `command.replay_conflict`, sans interrompre l’opération initiale. Le serveur doit traiter cette erreur séparément des erreurs terminales ordinaires.

Les réponses et marqueurs sont conservés 15 minutes après terminaison, dans le processus actif. Le journal est borné à 1024 commandes ; sa saturation produit `client.busy`. Les commandes de session active ne sont pas évincées. Une session interrompue ne peut pas reprendre par rejeu d’une ancienne commande après reconnexion. Un doublon du résultat serveur reçoit à nouveau son accusé sans répéter ses effets d’interface. Ces garanties ne survivent pas au redémarrage du client.

Limite symétrique : 2 Mio de JSON UTF-8 par message complet, Base64 compris. La fragmentation WebSocket de transport reste acceptée et la taille est contrôlée pendant l’accumulation. Pas de découpage applicatif implicite. Les propriétés JSON dupliquées et les identifiants/timestamps de type incorrect sont refusés. Les envois sont sérialisés pour ne pas chevaucher deux appels `sendText`.

Les erreurs du nouveau parcours portent des codes et n’exposent pas de texte technique libre. Les codes métier existants sont conservés lorsque pertinents ; prévoir aussi `protocol.invalid`, `protocol.unsupported`, `session.invalid`, `documents.mismatch`, `mode.unknown`, `mode.unavailable`, `client.busy` et `command.replay_conflict`. Les annulations locales sont transmises par `user_cancel`.

La comparaison des documents contrôle la cohérence des métadonnées entre demandes. Elle ne démontre pas la correspondance entre les documents annoncés et `dataToSign` : la préparation DSS reste sous la responsabilité du serveur.

## Validation

**Validation : 135 tests ciblés réussis, aucune erreur ni test ignoré**, sous Xvfb. Les tests JavaFX exercent le service WSS, `InternalAPI`, les flows et les contrôles FXML réels avec un support simulé. Ils vérifient notamment : PIN incorrect puis corrigé et tentatives restantes, un ou plusieurs certificats, absence d’envoi de certificat avant consentement, clics répétés, nouvelle saisie imposée pendant la signature, annulation et expiration, conservation des documents lors d’un échec serveur, attente de finalisation et fermeture à la réussite. Les tests existants du protocole et du parcours local hors WSS sont également exécutés.

Captures reproductibles de l’interface JavaFX, avec documents et certificats de démonstration :

- [Déverrouillage](captures/deverrouillage.png)
- [Certificat prêt et consentement](captures/certificat-pret.png)
- [Finalisation serveur](captures/finalisation.png)

Génération : `xvfb-run -a mvn -q -Daccesskit.skip=true -Dtest=LocalSigningViewTest -DlocalSigning.capture=true -Desupdssclient.language=fr test`.

Restent nécessaires : validation conjointe avec esup-signature, signatures avec les supports et magasins réels, et vérification sur chaque système de la fermeture des sélecteurs natifs lors d’une expiration ou déconnexion. Un résultat tardif de l’ajout ne peut plus enregistrer une configuration après son annulation.

## Diagnostic de fermeture après résultat serveur et saisie P12

L’ACK WSS confirme la réception du résultat, pas l’exécution du callback JavaFX. Les journaux du client tracent maintenant l’acceptation du résultat, la programmation de l’ACK, la fin de session, la demande de fermeture, l’entrée dans le callback JavaFX, la visibilité finale de la fenêtre et la libération du poste. Les identités du service, de la fenêtre et du contrôleur permettent de distinguer les associations et les réouvertures. Aucun secret ni contenu de document n’est ajouté à ces traces.

Un déclencheur du symptôme a été reproduit avec un vrai fichier PKCS12 généré dans le test et un lot de deux signatures : une commande de découverte contenant `sessionId: null` restait dans le journal ; sa lecture comme chaîne provoquait `UnsupportedOperationException: JsonNull` lors de la terminaison, après l’envoi de `session_result_ack` et avant la fermeture. Le journal traite désormais explicitement ce champ facultatif nul comme une absence de session. Le test de régression a échoué avant ce correctif et passe après, avec réception de l’ACK puis fermeture de la vue.

Deux autres défauts de séquencement sont couverts : la libération du poste attend maintenant la fin du nettoyage cryptographique et du callback JavaFX de fermeture, y compris si la connexion tombe entre les deux ; `hide()` est exécuté même si une autre opération de nettoyage échoue. Les mises à jour différées sont associées à une génération de fenêtre, afin qu’un ancien callback ne réouvre pas une vue terminée et qu’une ancienne fermeture ne touche pas une nouvelle session. Les exceptions de nettoyage sont journalisées.

Le contrôle du client réellement lancé a identifié Java 21 et les classes provenant de `target/classes`. Avant modification, le bytecode des trois classes principales chargé en mémoire correspondait au bytecode présent sur disque. Le premier nouvel essai réel a fermé sa fenêtre sans reproduire l’incident initial ; il ne permet donc pas d’attribuer avec certitude cet incident au déclencheur `sessionId: null`.

Après redémarrage pour charger le correctif, l’essai réel du 16 décembre 2026 à 15:36 a enregistré : `SUCCEEDED` et ACK à 15:36:20.830 ; callback JavaFX à 15:36:20.831 ; fenêtre masquée (`visible=false`) à 15:36:20.839 ; poste libéré à 15:36:20.840. Une seule demande de mot de passe P12 apparaît dans cette session. Le client reste actif en arrière-plan.

Pour le P12, la connexion était déjà déverrouillée après la première saisie, mais la vue réactivait un champ vide lors du consentement. La vue mémorise uniquement le fait qu’une saisie a déjà été fournie et masque alors ce champ au consentement. Elle ne conserve pas le mot de passe pour le rejouer. Un support demandant explicitement une nouvelle authentification pendant la signature peut toujours afficher une nouvelle demande. Le test PKCS12 réel vérifie une seule demande du mot de passe pour deux signatures.

Validation complémentaire : **148 tests ciblés réussis**, aucune erreur ni test ignoré, avec JavaFX sous Xvfb. Le contrat WSS, les résultats serveur et la déduplication restent inchangés. Aucun ordre supplémentaire ni fermeture après `sign_response` n’a été ajouté.

## Consentement P12 en un clic et attente de finalisation

Pour un P12 contenant une seule clé de signature, la saisie du mot de passe puis le premier clic explicite sur « Signer ce lot » portent la demande de signature. Après déverrouillage, cette demande est exécutée seulement si le certificat est unique ; aucun second clic n’est demandé. Si le P12 contient plusieurs clés, le client exige le choix du certificat puis sa confirmation explicite. Une annulation ou une expiration neutralise la demande en cours. Aucun mot de passe n’est rejoué automatiquement après une erreur.

La vue distingue désormais « Signatures calculées sur ce poste » de l’enregistrement des documents dans esup-signature. Pendant cette attente, les boutons de signature et d’annulation sont masqués. La fenêtre reste ouverte jusqu’au résultat serveur, conformément au contrat WSS. Le client ne prétend pas connaître le compteur de finalisation serveur, qui n’est pas transporté par les messages actuels.

Pour le lot de trois signatures de la capture du 16 décembre 2026 à 15:50 : le calcul local est terminé à 15:50:29.720 ; `SUCCEEDED` est reçu à 15:50:47.024 ; la fenêtre est masquée à 15:50:47.039. L’état intermédiaire « 3 signatures calculées / 1 document finalisé » décrit deux phases différentes et n’est pas un échec de fermeture après résultat.

Les tests utilisent des P12 générés avec une ou plusieurs clés. Ils vérifient que le P12 à certificat unique transmet `certificate_response` après un seul clic, que le P12 à plusieurs certificats ne le transmet pas avant le choix et la confirmation, et que la fenêtre reste ouverte après les signatures jusqu’à `session_result`.

Validation de cette évolution : **149 tests ciblés réussis**, aucune erreur ni test ignoré, avec génération des captures JavaFX sous Xvfb.

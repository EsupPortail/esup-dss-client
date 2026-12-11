![ESUP-DSS-CLIENT](https://github.com/EsupPortail/esup-dss-client/raw/master/src/main/resources/images/logo.png)

# Esup-DSS-Client

Esup-DSS-Client est la nouvelle passerelle entre le poste client et Esup-Signature https://github.com/EsupPortail/esup-signature

Cette application est necessaire pour effectuer des signatures eIDas (RGS**) dans le cadre de la librairie DSS Signature (présente dans Esup-Signature : https://github.com/esig/dss).
Esup-DSS-Client remplace l’utilisation du client NexU (https://github.com/nowina-solutions/nexu), qui n’est plus maintenu depuis 2018.
Plus de détails sur le wiki : https://www.esup-portail.org/wiki/display/SIGN 

Esup-DSS-Client est à installer sur tous les postes clients des utilisateurs qui ont besoin de signer avec un certificat local ou materiel.

Le code de l’application NexU (sous license EUPL) a été partiellement repris pour coder cette nouvelle application. Les principaux changements par rapport à NexU sont :

* Compatibilté OpenJDK et OpenJFX
* Suppression des dépendances non livrées avec NexU qui empêchaient la compilation
* Ajout d’un plugin utilisant les capacités d’OpenSC pour se connecter aux périphériques materiel de manière native sous Linux, Windows et macOS
* Pour fonctionner, le module OpenSC doit être installé sur la machine. Ce projet est disponible ici : https://github.com/OpenSC/OpenSC. Comme l’accès au support crypto est natif (pcsc, apdu) il n’est pas nécessaire d’installer un pilote sur la machine cliente.

Le code présent dans ce dépôt permet de générer les installateurs pour les systèmes d’exploitation Windows, MacOS et Linux

Esup-DSS-Client se connecte à Esup-Signature en WSS et peut prendre en charge plusieurs documents au cours d’une même session de signature.

## Compilation / Obtention des installateurs

### Sous Linux

En lancant :

``` mvn clean install ```

Vous obtenez dans ./target les fichiers :

esup-dss-client-installer.jar pour l'installation sous Linux
esup-dss-client-win64.zip pour l'installation sous Windows

Pour obtenir le jar seul :

``` mvn clean package ```

### Sous macOS
Pour obtenir l’installateur PKG, il faut être sous macOS. Voici les prérequis à installer :

* git (et donc les outils Xcode)
* brew (voir https://brew.sh/index_fr)
* maven via brew (brew install maven)

Modifier le code installateur en cas de signature du package dans src/izpack/pkg.sh

Pour obtenir l’installateur PKG pour Intel :

``` mvn clean package -Dmac.os=true -Pmac-x64 ```

Pour obtenir l’installateur PKG pour Apple Silicon :

``` mvn clean package -Dmac.os=true -Pmac-aarch64 ```

## Pour plus d'informations voir : 

https://www.esup-portail.org/wiki/display/SIGN/Esup-DSS-Client

## Langue de l’application

Dans **Préférences → Langue**, choisir **Système**, **Français**, **Anglais** ou
**Espagnol**, puis cliquer sur **Enregistrer** et redémarrer l’application.
Le choix est conservé dans les préférences locales de l’utilisateur. **Annuler**
ne le modifie pas ; **Remise à zéro** revient au choix **Système**.

La langue est choisie une fois au démarrage, dans cet ordre :

1. Propriété JVM `esupdssclient.language`, si elle est renseignée.
2. Choix enregistré dans les préférences.
3. Langue d’affichage du système si le choix est **Système**.

Les langues reconnues sont le français, l’anglais, l’espagnol et le néerlandais
(traduction partielle, disponible via le système ou la propriété JVM). Toute
langue non prise en charge et toute traduction manquante utilisent l’anglais.

Exemple : `java -Desupdssclient.language=fr-FR -jar esup-dss-client.jar`.
Utiliser `en` pour l’anglais ou `es` pour l’espagnol. Cette propriété doit précéder
`-jar` et prend le pas sur le choix enregistré. Les requêtes reçues via `userLocale`
ne changent pas la langue globale.

Les ressources `src/main/resources/bundles/*.properties` sont encodées en UTF-8.
Les écrans Java et FXML utilisent le service `I18n`. Pour les nouveaux messages,
utiliser `I18n.text("cle")` ou `I18n.text("cle", argument)` ; doubler les apostrophes
uniquement dans les modèles paramétrés interprétés par `MessageFormat`.

## Accessibilité et vérifications

Les formulaires de préférences, de mot de passe et de sélection de bibliothèque
ou de certificat logiciel relient leurs libellés aux contrôles. Les associations
exposent le nom de l’instance dans les actions répétées et conservent le focus lors
d’un changement d’état. Les contrôles possèdent un indicateur de focus visible.

**Limite Linux / Orca :** JavaFX 23 utilisé par le projet ne fournit pas de backend
accessible GTK/AT-SPI. Des libellés JavaFX corrects ne suffisent donc pas à permettre
la lecture par Orca. Le backend GTK hérite de `Application.createAccessible()`,
qui renvoie `null`, contrairement aux backends Windows et macOS :
[sources OpenJFX 23](https://github.com/openjdk/jfx/blob/jfx23/modules/javafx.graphics/src/main/java/com/sun/glass/ui/Application.java),
[backend GTK](https://github.com/openjdk/jfx/blob/jfx23/modules/javafx.graphics/src/main/java/com/sun/glass/ui/gtk/GtkApplication.java).
Ce changement ne résout pas cette limite et ne constitue pas une déclaration de
conformité. Pour prendre en charge Orca, il faudra qualifier une interface exposée
à AT-SPI (par exemple GTK ou une interface web dans un navigateur accessible), ou
un runtime apportant une passerelle JavaFX/AT-SPI effectivement testée.

Recette manuelle à effectuer sur les plateformes distribuées :

- Parcourir les associations avec Tab et Maj+Tab, puis activer les boutons avec
  Entrée ou Espace ; vérifier que l’instance est identifiable dans chaque action.
- Ajouter une association au clavier, coller son URL, annuler avec Échap ; vérifier
  le retour au bouton d’ouverture. Copier le code sans utiliser la souris.
- Pendant une reconnexion, vérifier que le focus ne revient pas au début de la
  liste ; après suppression de la ligne active, vérifier son retour sur Ajouter.
- Vérifier les noms des champs avec NVDA sous Windows et VoiceOver sous macOS.
  Sous Linux, suivre séparément le blocage AT-SPI avant de valider avec Orca.
- Tester français et anglais, redimensionnement, agrandissement système et focus
  visible sur tous les boutons, champs, cases à cocher et listes.

Les tests de ressources et de contrôles peuvent être lancés sous Linux avec :

```sh
xvfb-run -a mvn -Dtest=I18nTest,DssClientAccessibilityTest test
```

Ces tests vérifient les ressources, les associations de libellés et la conservation
du focus JavaFX ; ils ne vérifient pas la restitution vocale par un lecteur d’écran.

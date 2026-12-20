<div align="center">

<img src="../images/mingji-icon.png" alt="Icône de Mingji" width="80" />

# Mingji 明迹

Voyez ce que font les applications au premier plan et en arrière-plan, puis choisissez de les garder, de les restreindre, de les désactiver ou de les désinstaller.
<br>Pour les utilisateurs Android prêts à effectuer une configuration du débogage sans fil : ni root ni ordinateur, les données enregistrées restent sur le téléphone.

**[Télécharger l’APK](https://github.com/libai4hao/Mingji/releases/latest)**

<sub>Android 11 ou version ultérieure · ARM64 · APK d’environ 6 Mo · <a href="../../LICENSE">Apache 2.0</a></sub>

[简体中文](../../README.md) · [English](README.en.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · [Español](README.es.md) · [Deutsch](README.de.md) · **Français** · [हिन्दी](README.hi.md) · [Bahasa Indonesia](README.id.md) · [Português (Brasil)](README.pt-BR.md) · [Русский](README.ru.md)

<sub>Les liens ci-dessus sont des traductions du README ; l’interface de l’application ne prend en charge que le chinois et l’anglais.</sub>

</div>

> **Ce dépôt est une compilation personnelle.** C’est une bifurcation personnelle de [ybblab/Jiumi](https://github.com/ybblab/Jiumi), renommée Mingji, avec son propre nom de paquet `com.libai4hao.mingji` et un certificat de signature généré localement. Elle ne partage ni le nom de paquet ni la clé de signature avec le Jiumi d’origine ni avec les compilations précédentes : aucune ne peut s’installer par-dessus une autre ni la mettre à jour. Le lien « Télécharger l’APK » ci-dessus mène aux [versions de ce dépôt](https://github.com/libai4hao/Mingji/releases/latest). Avant de passer d’une compilation précédente, exportez vos données dans l’application : la désinstallation efface les données de surveillance locales ainsi que les sauvegardes des fichiers d’installation des applications supprimées depuis Mingji (pour en conserver une, restaurez-la d’abord dans Apps › Uninstalled), et les fichiers exportés restent où vous les avez enregistrés.

> Cette page est une traduction de l’anglais.

> Note sur les changements récents : « Désinstaller pour tous les utilisateurs » n’apparaît qu’en mode expert ; les lectures répétées de la liste des applications sont repliées par défaut dans « À surveiller » ; exportez les données avant de changer de version.

## Aperçu de l’application

<p align="center">
  <a href="../images/monitor.en.png"><img src="../images/monitor.en.png" width="196" alt="30 jours d’activité avec carte de chaleur" /></a>&nbsp;
  <a href="../images/monitor-week.en.png"><img src="../images/monitor-week.en.png" width="196" alt="Tendance sur 7 jours avec carte de chaleur" /></a>&nbsp;
  <a href="../images/by-app.en.png"><img src="../images/by-app.en.png" width="196" alt="Applications classées par accès et activité en arrière-plan" /></a>&nbsp;
  <a href="../images/app-detail.en.png"><img src="../images/app-detail.en.png" width="196" alt="Courbe d’activité d’une application sur 30 jours" /></a>
</p>

<p align="center">
  <a href="../images/timeline.en.png"><img src="../images/timeline.en.png" width="196" alt="Chronologie de l’activité des applications" /></a>&nbsp;
  <a href="../images/by-type.en.png"><img src="../images/by-type.en.png" width="196" alt="Activité regroupée par type" /></a>&nbsp;
  <a href="../images/apps.en.png"><img src="../images/apps.en.png" width="196" alt="Applications regroupées par origine" /></a>&nbsp;
  <a href="../images/connection.en.png"><img src="../images/connection.en.png" width="196" alt="Quatre modes de démarrage : débogage sans fil, débogage réseau, Shizuku et root" /></a>
</p>

<p align="center"><sub>Ces écrans utilisent des données d’exemple. Les applications et les adresses sont fictives. Touchez une image pour l’agrandir.</sub></p>

## Fonctionnalités

### Comprendre l’activité

| Fonctionnalité | Ce que vous pouvez faire |
| --- | --- |
| Vue d’ensemble | Consultez le total, la tendance, la moyenne, le pic et les accès en arrière-plan pour **la session, aujourd’hui, 7 jours ou 30 jours**. Touchez ou parcourez la courbe pour lire une période. Les périodes sans surveillance ni données portent la mention **No records**. |
| Activités à examiner | Repérez avec la **carte de chaleur** les jours et heures qui ressortent, puis examinez les envois de données en arrière-plan, l’activité sensible en arrière-plan, les lectures répétées en peu de temps et les tentatives répétées après un refus. Les lectures répétées de la liste des applications et des données d’usage sont repliées à part : sans alerte et sans couleur sur la carte de chaleur. |
| Classement par application | Trouvez les applications les plus actives, au total ou en arrière-plan, et comparez les données consultées. Les tâches système courantes sont repliées dans une section à part. |
| Fiche d’application | Suivez une seule application sur la même courbe. Touchez un type de données pour n’afficher que lui dans la courbe et la chronologie. Le profil de l’application indique ce que le téléphone rapporte à son sujet. |
| Journal d’activité | Consultez **56 types d’accès répartis en 12 groupes**, dont les accès à la localisation, au presse-papiers et aux identifiants de l’appareil. Affichez les événements par heure, application ou type, et filtrez les activités en arrière-plan. |
| Activité réseau | Consultez les adresses de connexion et les mesures de trafic disponibles pour chaque application. Lorsque la journalisation des domaines est activée, les connexions affichent aussi le domaine auquel elles correspondent. |
| Historique système | Ouvrez la fiche d’une application pour consulter les accès aux autorisations et les totaux conservés par Android. Ils incluent certaines activités qui précèdent le début de la surveillance. |
| Profil de l’application | Ouvrez la fiche d’une application pour voir ce que le téléphone indique à son sujet : version et niveaux de SDK, taille de l’APK et découpes, HTTP en clair et débogable, identifiant utilisateur partagé, empreintes du certificat de signature (touchez pour copier), applications partageant son UID ou son signataire, bibliothèques natives par architecture, et les composants déclarés des quatre types. Uniquement ce que le téléphone rapporte ; les longues listes affichent d’abord les 20 premières entrées. |
| Limites en arrière-plan | Dans la fiche d’une application, voyez si elle s’exécute et forcez son arrêt au besoin ; placez-la dans le groupe de veille Restreint du système ou annulez ce choix ; annulez ou rétablissez son exemption de batterie. Chaque modification demande confirmation puis relit l’état depuis le système ; seules les limites posées par Mingji peuvent être annulées ici. |
| Ordre des applications | Dans Settings › App management › App order, triez par nom ou, dans chaque groupe, par date d’installation, de désactivation ou de désinstallation, du plus récent au plus ancien ou l’inverse. Les applications dont la date est inconnue figurent en dernier. |
| Exporter une application | Depuis la fiche d’une application, exportez les enregistrements de cette application : la même archive que dans Settings › Logs › Export logs, avec en plus `summary.md` (les totaux de la période dans un tableau, avec un tableau par type de donnée et un tableau des raisons de démarrage des processus) et `app/profile.json` (ce que le téléphone indique sur l’application). |

### Surveillance et journaux

| Fonctionnalité | Ce que vous pouvez faire |
| --- | --- |
| Liste d’autorisation de la surveillance | Choisissez les applications à ne pas surveiller dans **Settings › Monitoring › Monitoring allowlist**. Mingji ne crée plus d’entrées pour elles et masque celles enregistrées. Elles réapparaissent quand vous retirez l’application. L’activité de la période exclue n’est pas récupérée. |
| Notifications | Pendant la surveillance, une notification affiche le temps écoulé et un bouton d’arrêt. Vous pouvez la désactiver dans **Settings › Notifications**. L’arrêt attend d’abord que le moniteur termine ; si cela n’est pas confirmé en 30 secondes, la carte en donne la raison et propose **End anyway**. Avec **Show summary**, elle affiche **le nombre d’accès de la session et combien ont eu lieu en arrière-plan**, sans nom d’application. Avec **Attention alerts**, vous êtes averti d’une nouvelle activité à examiner, une fois par application et par type d’alerte au cours d’une session. Avec la journalisation des domaines activée, une notification de journalisation des domaines reste affichée, indique son état actuel (en cours ou en pause) et permet de l’arrêter ; l’interrupteur ici ne la concerne pas. |
| Export des journaux | Dans **Settings › Logs › Export logs**, enregistrez les entrées d’une période choisie dans une archive ZIP : les entrées une à une, les sessions de surveillance, les tables brutes et un `summary.md` des totaux avec les raisons de démarrage des processus. |

## Gérer les applications

Les applications sont regroupées selon leur source d’installation. Ouvrez la fiche d’une application pour consulter son activité et décider si vous souhaitez intervenir. Vous déclenchez les actions de gestion. Après chaque modification, Mingji relit l’état fourni par Android pour confirmer qu’elle a été appliquée. Si Android la refuse, Mingji en affiche la raison.

<p align="center">
  <a href="../images/app-disable.en.png"><img src="../images/app-disable.en.png" width="250" alt="Démonstration sur le site de la confirmation de la désactivation d’une application" /></a>&nbsp;
  <a href="../images/app-delete.en.png"><img src="../images/app-delete.en.png" width="250" alt="Démonstration sur le site de la confirmation de la désinstallation et du message de sauvegarde" /></a>&nbsp;
  <a href="../images/app-restore.en.png"><img src="../images/app-restore.en.png" width="250" alt="Démonstration sur le site des options pour restaurer une application désinstallée ou effacer sa sauvegarde" /></a>
</p>

| Action | Résultat |
| --- | --- |
| Autorisations | Activez ou désactivez les autorisations une par une depuis **Permissions**, sur la fiche de l’application. L’interrupteur **Manageable permissions** désactive toutes les autorisations à la fois. Lorsque vous réactivez cet interrupteur, seules les autorisations que Mingji a désactivées sont rétablies. Les autorisations verrouillées par le système sont affichées en lecture seule. Une autorisation que le système accorde avec une autre (accorder la localisation précise accorde aussi l’approximative) est marquée « Granted through its group » ; l’interrupteur de cette ligne ne change que l’autorisation explicite. Les interrupteurs plus bas, sous System switches, désactivent ou réactivent les opérations de l’application une par une ; certains systèmes interdisent au shell de les modifier, et l’interrupteur indique alors qu’il n’a pas pu la désactiver. |
| Vue d’ensemble des autorisations | Dans Settings › App management › Permission overview, voyez par groupe d’autorisations celles que les applications de ce téléphone déclarent et combien sont accordées. La page est en lecture seule ; ouvrez une application pour modifier ses autorisations sur sa propre page. |
| Accès spéciaux | Dans Settings › App management › Special access figurent, pour l’affichage par-dessus les autres applications, la modification des réglages système, l’accès à tous les fichiers et l’accès à l’utilisation, les applications définies explicitement : celles autorisées une par une, celles refusées ou ignorées seulement comptées. La page est en lecture seule — cela se règle dans les réglages du système — et ce que le téléphone ne signale pas est indiqué à part. |
| Modifications effectuées | Dans Settings › App management › Changes made here figurent les modifications apportées par Mingji que le système signale toujours comme actives, une ligne chacune : autorisations désactivées, accès spéciaux désactivés, groupe de veille Restreint et exemption de batterie annulée ; Restore en rétablit une. Les règles réseau se rétablissent dans Network access. |
| Accès au réseau | Sur les appareils compatibles, bloquez ou rétablissez l’accès au réseau d’une application avec le pare-feu d’Android, sans occuper l’emplacement VPN. L’interrupteur est verrouillé et affiche la raison si l’application partage un UID avec d’autres applications, si un autre outil a défini la règle ou si Mingji ne peut pas confirmer que seule cette application sera affectée. |
| Désactiver ou activer | L’application est désactivée pour l’utilisateur actuel uniquement ; l’application et ses données sont conservées. Vous pouvez la réactiver dans **Apps › Disabled**. Les applications désactivées portent un symbole en forme de flocon. |
| Application réactivée | Si Mingji détecte qu’une application qu’il a désactivée a été réactivée, **Re-enabled** apparaît dans la liste et sur sa fiche. La chronologie indique l’heure de détection. Si vous activez **Settings › App management › Disable again when re-enabled**, Mingji désactive de nouveau l’application. |
| Désinstaller une application que vous avez installée | Saisissez le nom complet du paquet pour confirmer. Mingji sauvegarde l’APK de base et les APK fractionnés éventuels. Vous pouvez tenter de réinstaller l’application depuis **Apps › Uninstalled**. Chaque sauvegarde enregistre le paquet, la version, le certificat de signature et le SHA-256 de chaque APK ; la restauration les vérifie tous, et une sauvegarde faite par un Mingji plus ancien ou modifiée depuis n’est pas installée. **La désinstallation efface les données de l’application. La sauvegarde contient uniquement les fichiers d’installation.** |
| Désinstaller une application préinstallée | Activez **Allow uninstalling preinstalled apps** dans **Settings › App management** pour désinstaller les applications préinstallées prises en charge pour l’utilisateur actuel uniquement ; la copie d’usine et les données sont conservées et peuvent être restaurées depuis Apps › Uninstalled. Ce n’est qu’avec **Expert mode** activé qu’apparaît en bas « Désinstaller pour tous les utilisateurs… » : le paquet partagé est supprimé, les données de tous les utilisateurs et profils de travail sont effacées et l’opération est irréversible sur le téléphone (la sauvegarde ne couvre que l’utilisateur actuel). La confirmation affiche la portée et demande le nom du paquet. |

Dans **Settings › App management**, le champ **Runs as** indique sous quelle identité les actions sont exécutées. Avec un accès root, ou avec Shizuku lancé en root, la désactivation et l’activation des applications ainsi que la désinstallation et la restauration des applications préinstallées s’exécutent en root. Mingji peut ainsi modifier les applications système que le téléphone interdit à l’utilisateur shell de modifier. Avec le débogage sans fil ou réseau, ces actions s’exécutent en tant qu’utilisateur shell. Si le téléphone bloque la modification d’une application système, Mingji en affiche la raison. Le shell désinstalle et restaure les applications que vous avez installées. La désinstallation ne concerne que l’utilisateur actuel. Une copie dans un profil professionnel ou un second espace est conservée.

Les composants essentiels du système sont protégés par défaut. Modifier un composant dont dépend le téléphone peut perturber certaines fonctions du système. Mingji affiche un avertissement avant toute modification de ce type.

## Comment Mingji détecte-t-il les activités en arrière-plan sans accès root ?

Pendant l’exécution des applications, Android fournit des journaux d’accès aux autorisations, des tables de connexions, des traces système et des journaux d’événements. Le moniteur de Mingji lit les signaux disponibles en tant qu’**utilisateur shell**. L’application les organise à l’aide de règles et les enregistre dans une base de données sur votre téléphone. La surveillance n’injecte aucun code dans les autres applications. Vous devez déclencher vous-même la désactivation ou la désinstallation des applications, le retrait des autorisations ou le blocage de l’accès au réseau depuis la gestion des applications.

<p align="center"><img src="../images/how-it-works.en.png" alt="Les applications génèrent des signaux du système Android. Le moniteur de Mingji les lit en tant qu’utilisateur shell. L’application organise les événements enregistrés et les conserve sur le téléphone. La journalisation facultative des domaines reçoit les requêtes DNS via un VPN local." width="900" /></p>

| Source des signaux | Ce que Mingji peut voir |
| --- | --- |
| Journaux d’accès aux autorisations (AppOps) | Quelle application a utilisé une autorisation et à quel moment, avec l’historique conservé par Android. |
| Tables de connexions | Les adresses auxquelles les applications se sont connectées. Les tables sont relevées toutes les cinq secondes par défaut. |
| Traces système (Perfetto) | Les appels identifiables aux services système et le trafic par connexion quand le système le permet. |
| Journaux d’événements | Quand un processus a démarré et la raison enregistrée par Android. |

### Quatre modes de connexion

| Méthode | Convient à | Première configuration | Après un redémarrage |
| --- | --- | --- | --- |
| **Débogage sans fil** (recommandé) | La plupart des téléphones, sans root ni ordinateur | Se connecter au Wi-Fi et saisir une fois un code sur le téléphone | L’association est conservée. Le Wi-Fi et le débogage sans fil doivent être actifs |
| **Débogage réseau** | Téléphones dont un port ADB est déjà ouvert | Rechercher ou saisir le port, puis autoriser dans Android si demandé. Sans code | Le téléphone doit rouvrir le port |
| **Shizuku** | Les utilisateurs de Shizuku | Lancer Shizuku et autoriser Mingji | Shizuku doit être lancé |
| **Root** | Téléphones rootés | Autoriser Mingji dans le gestionnaire root | Fonctionne tant que l’autorisation est valable |

Les quatre exécutent le moniteur en tant qu’utilisateur shell. Seuls l’accès root, ou Shizuku lancé en root, exécutent en root les actions de gestion décrites plus haut.

> **Sécurité du débogage réseau :** Mingji se connecte uniquement à l’adresse locale du téléphone et n’ouvre jamais de port à votre place. Un port ouvert avec `adb tcpip` ou une méthode similaire est en général accessible aux autres appareils du même réseau. Utilisez-le uniquement sur un réseau de confiance, refusez les demandes de débogage inconnues et fermez le port lorsque vous n’en avez plus besoin.

La **journalisation facultative des domaines** utilise un VPN local pour recevoir les requêtes DNS et ne les transmet sans modification aux serveurs DNS du réseau utilisé que lorsque Android autorise le DNS en clair. Le reste du trafic va directement à sa destination. La journalisation des domaines occupe l’emplacement VPN du système. Si Android signale que le DNS privé chiffre les requêtes (y compris lorsque le mode Automatique l’a activé) ou qu’un fournisseur est configuré (mode strict), Mingji retire son VPN DNS et laisse le résolveur système d’Android traiter les requêtes, sans jamais les rétrograder en DNS en clair ; la journalisation reprend automatiquement dès que le réseau n’exige plus de chiffrement. Le DNS chiffré intégré à une application (comme DoH) reste hors de sa portée. Tant qu’elle est active, la notification affiche l’état actuel et un bouton d’arrêt. Elle est rétablie après un redémarrage du téléphone ou une mise à jour de Mingji, si le système laisse Mingji démarrer au démarrage (sur certains systèmes, comme ColorOS, il faut l’autoriser dans le démarrage automatique) ; pas si l’autorisation VPN a été révoquée ou si une autre application occupe l’emplacement VPN.

## Télécharger et démarrer la surveillance

1. Sur un téléphone ARM64 équipé d’Android 11 ou d’une version ultérieure, téléchargez et installez l’APK depuis [GitHub Releases](https://github.com/libai4hao/Mingji/releases/latest).
2. Au premier lancement de Mingji, choisissez un mode de démarrage. Pour le débogage sans fil, qui est le mode recommandé, connectez-vous au Wi-Fi et suivez la procédure pour autoriser les notifications et activer les options pour les développeurs. Saisissez dans la notification de Mingji le code d’association à six chiffres affiché par le système. Si la notification n’est pas utilisable, touchez “Can’t type in the notification?” à l’étape 3 et saisissez le code en écran partagé, dans une petite fenêtre ou via la vignette des Réglages rapides. Si un port ADB est déjà ouvert, vous pouvez aussi choisir le débogage réseau.
3. Dans l’écran **Monitor**, appuyez sur **Start monitoring**. Une notification permanente s’affiche tant que la surveillance est active. Vous pouvez arrêter la surveillance depuis la notification ou l’application.

<p align="center">
  <a href="../images/pairing-split.en.png"><img src="../images/pairing-split.en.png" width="196" alt="Autres façons d’associer : écran partagé ou petite fenêtre" /></a>&nbsp;
  <a href="../images/pairing-tile.en.png"><img src="../images/pairing-tile.en.png" width="196" alt="Autres façons d’associer : vignette des Réglages rapides" /></a>
</p>

Après un redémarrage du téléphone, une mise à jour de Mingji ou une interruption du service de débogage, Mingji tente de reprendre la même session lorsque la connexion choisie est disponible, puis à nouveau quand vous revenez dans l’application. Si la carte affiche **Monitoring interrupted**, rétablissez la connexion puis appuyez sur **Resume**. Le temps d’interruption n’est pas compté dans la durée de surveillance.

Si le moniteur s’arrête avec le débogage réseau, Mingji essaie le dernier port utilisé ou recherche à nouveau un port local pour reprendre la session. La carte signale l’absence de port ou le besoin d’une autorisation.

Si vous utilisez le débogage sans fil, activez aussi le débogage USB : sans lui, Android peut désactiver le service de débogage à la perte du Wi-Fi et mettre fin à la surveillance. **Settings › Connection › Backup connection** est désactivé par défaut et ne convient qu’aux téléphones dont le système fournit déjà un port ADB réservé à l’appareil. Mingji le vérifie et le réutilise, sans en ouvrir un autre.

**En cas de problème :** si l’appairage ou la connexion en débogage sans fil échoue, touchez « Copy pairing diagnostics » sur la page d’appairage ; les ZIP de journaux exportés contiennent aussi `diagnostics/pairing.log` et `diagnostics/monitor.txt` (sans données de surveillance). Si le système refuse une action de gestion, la page affiche la raison renvoyée, et la requête et la sortie complètes figurent dans Settings › App management › Management log et dans `raw/user_actions.csv` d’une exportation. Joignez ces diagnostics à votre signalement et retirez d’abord ce que vous ne voulez pas partager.

## Confidentialité et limites

- **Les données enregistrées restent sur votre téléphone.** Mingji ne gère aucun compte et ne transfère pas les journaux de surveillance. L’application peut rechercher des mises à jour sur GitHub. Si vous choisissez d’effectuer une mise à jour, elle télécharge l’APK et vérifie sa taille, son empreinte SHA-256 et sa signature. La recherche de mises à jour peut être désactivée.
- **Le journal décrit les activités et les connexions.** Mingji peut signaler qu’une autorisation a été utilisée ou qu’un accès a été refusé. Il ne peut pas lire les messages, les mots de passe ni le contenu du trafic réseau.
- **La couverture dépend du système.** Les connexions brèves peuvent se terminer entre deux relevés. Certaines actions, comme la lecture directe de fichiers, peuvent ne produire aucun signal exploitable. La mesure du trafic par connexion exige Android 14 ou une version ultérieure et doit être prise en charge par le système. Mingji écarte certaines activités qu’il ne peut pas confirmer afin de limiter les fausses alertes.
- **La vue d’ensemble et le classement comptent différemment.** La vue d’ensemble est complétée par les totaux par période conservés par Android et peut donc inclure du temps antérieur à la surveillance. Le classement ne compte que les entrées individuelles de Mingji. Au-delà de 30 jours de session, la vue **Session** et le résumé de la notification ne comptent que les 30 derniers jours encore conservés, la même période que **30 days**.
- **Les enregistrements sont conservés 30 jours.** Les données de surveillance plus anciennes sont supprimées au fil de la fenêtre glissante ; ce que vous avez fait aux applications est conservé. Les exports, la vue d’ensemble et le classement couvrent cette fenêtre.
- **La surveillance augmente la consommation de batterie.** La consommation dépend de l’activité des applications. Arrêtez la surveillance depuis la notification lorsque vous n’en avez plus besoin.

## Compiler à partir du code source

JDK 17 et le SDK Android sont requis.

```sh
cd code
./gradlew :app:assembleDebug
```

Les catégories de surveillance, les règles d’alerte et les applications protégées sont définies dans le [répertoire des règles](../../code/app/src/main/assets/rules/). Consultez [CONTRIBUTING.md](../../CONTRIBUTING.md) pour connaître l’organisation du code et la marche à suivre pour contribuer.

## Contributions et licence

Les signalements de problèmes et les demandes de modification sont les bienvenus. Signalez les problèmes de sécurité en privé en suivant les indications de [SECURITY.md](../../SECURITY.md).

Mingji est distribué sous [licence Apache 2.0](../../LICENSE). Les composants tiers et leurs licences sont répertoriés dans [NOTICE](../../NOTICE). Utilisez Mingji sur les appareils qui vous appartiennent ou que vous êtes autorisé à utiliser.

## Historique des étoiles

<a href="https://www.star-history.com/#libai4hao/Mingji&amp;Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=libai4hao/Mingji&amp;type=Date&amp;theme=dark" />
    <img alt="Historique des étoiles de Mingji sur GitHub" src="https://api.star-history.com/svg?repos=libai4hao/Mingji&amp;type=Date" />
  </picture>
</a>

<div align="center">

**Si Mingji vous aide à comprendre ce que font vos applications, donnez-lui une ⭐ sur GitHub.**

</div>

<div align="center">

<img src="../images/mingji-icon.png" alt="Ícone do Mingji" width="80" />

# Mingji 明迹

Veja o que os apps fazem em primeiro e segundo plano e decida se quer mantê-los, restringi-los, desativá-los ou desinstalá-los.
<br>Para usuários de Android dispostos a concluir uma configuração de depuração sem fio: não precisa de root nem de computador, os registros ficam no celular.

**[Baixar o APK](https://github.com/libai4hao/Mingji/releases/latest)**

<sub>Android 11 ou posterior · ARM64 · APK de cerca de 6 MB · <a href="../../LICENSE">Apache 2.0</a></sub>

[简体中文](../../README.md) · [English](README.en.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · [Español](README.es.md) · [Deutsch](README.de.md) · [Français](README.fr.md) · [हिन्दी](README.hi.md) · [Bahasa Indonesia](README.id.md) · **Português (Brasil)** · [Русский](README.ru.md)

<sub>Os links de idioma acima são traduções do README; a interface do app só tem chinês e inglês.</sub>

</div>

> **Este repositório é uma compilação pessoal.** É um fork pessoal de [ybblab/Jiumi](https://github.com/ybblab/Jiumi), renomeado para Mingji, com nome de pacote próprio `com.libai4hao.mingji` e certificado de assinatura gerado localmente. Não compartilha o nome de pacote nem a chave de assinatura com o Jiumi original nem com compilações anteriores, então um não pode ser instalado por cima do outro nem atualizado a partir dele. O link “Baixar o APK” acima leva às [versões deste repositório](https://github.com/libai4hao/Mingji/releases/latest). Antes de trocar de uma compilação anterior, exporte seus registros no app: desinstalar apaga os dados locais de monitoramento e os backups dos arquivos de instalação dos apps excluídos no Mingji (restaure antes em Apps › Uninstalled os que quiser manter), e os arquivos exportados ficam onde você os salvou.

> Esta página é uma tradução do inglês.

> Nota sobre mudanças recentes: “Desinstalar para todos os usuários” só aparece no modo especialista; as leituras repetidas da lista de apps ficam recolhidas por padrão em “Precisa de atenção”; exporte os dados antes de trocar de build.

## Visão geral do app

<p align="center">
  <a href="../images/monitor.en.png"><img src="../images/monitor.en.png" width="196" alt="Atividade de 30 dias com mapa de calor" /></a>&nbsp;
  <a href="../images/monitor-week.en.png"><img src="../images/monitor-week.en.png" width="196" alt="Tendência de 7 dias com mapa de calor" /></a>&nbsp;
  <a href="../images/by-app.en.png"><img src="../images/by-app.en.png" width="196" alt="Apps classificados por acessos e atividade em segundo plano" /></a>&nbsp;
  <a href="../images/app-detail.en.png"><img src="../images/app-detail.en.png" width="196" alt="Curva de atividade de um app em 30 dias" /></a>
</p>

<p align="center">
  <a href="../images/timeline.en.png"><img src="../images/timeline.en.png" width="196" alt="Linha do tempo da atividade dos apps" /></a>&nbsp;
  <a href="../images/by-type.en.png"><img src="../images/by-type.en.png" width="196" alt="Atividade agrupada por tipo" /></a>&nbsp;
  <a href="../images/apps.en.png"><img src="../images/apps.en.png" width="196" alt="Apps agrupados por origem" /></a>&nbsp;
  <a href="../images/connection.en.png"><img src="../images/connection.en.png" width="196" alt="Quatro modos de início: depuração sem fio, depuração por rede, Shizuku e root" /></a>
</p>

<p align="center"><sub>Estas telas usam dados de exemplo. Os apps e endereços são fictícios. Toque em uma imagem para ampliar.</sub></p>

## Recursos

### Entender a atividade

| Recurso | O que você pode fazer |
| --- | --- |
| Visão geral da atividade | Veja total, tendência, média, pico e acessos em segundo plano da **sessão, de hoje, de 7 dias ou de 30 dias**. Toque na curva ou deslize sobre ela para ver um intervalo. Intervalos sem monitoramento nem registros são marcados como **No records**. |
| Atividades que precisam de atenção | Use o **mapa de calor** para ver os dias e horários em destaque e revise envios de dados em segundo plano, atividade sensível em segundo plano, leituras repetidas em pouco tempo e tentativas repetidas após recusas. As leituras repetidas da lista de apps e dos registros de uso ficam recolhidas à parte: não geram alerta nem colorem o mapa de calor. |
| Classificação por app | Encontre os apps mais ativos no total ou em segundo plano e compare os dados acessados. O trabalho rotineiro do sistema fica recolhido em uma seção à parte. |
| Detalhes do app | Acompanhe um único app na mesma curva. Toque em um tipo de dado para mostrar apenas esse tipo na curva e na linha do tempo. O perfil do app mostra o que o telefone informa sobre ele. |
| Registros de atividade | Consulte **56 tipos de acesso em 12 grupos**, incluindo localização, área de transferência e identificadores do dispositivo. Veja os registros por horário, app ou tipo e filtre as atividades em segundo plano. |
| Atividade de rede | Veja os endereços das conexões e as medições de tráfego disponíveis para cada app. Se o registro de domínios estiver ativado, cada conexão também mostra o domínio correspondente. |
| Histórico do sistema | Abra os detalhes de um app para consultar os registros e totais de acesso a permissões que o Android mantém, incluindo algumas atividades anteriores ao início do monitoramento. |
| Perfil do app | Abra os detalhes de um app para ver o que o telefone informa sobre ele: versão e níveis de SDK, tamanho do APK e divisões, HTTP em texto claro e depurável, ID de usuário compartilhado, impressões do certificado de assinatura (toque para copiar), apps que compartilham o UID ou o signatário, bibliotecas nativas por arquitetura e os componentes declarados dos quatro tipos. Apenas o que o telefone informa; listas longas mostram as primeiras 20 entradas. |
| Limites em segundo plano | Nos detalhes de um app, veja se ele está em execução e force a parada quando precisar; coloque-o no grupo de espera Restrito do sistema ou desfaça isso; cancele ou restaure a isenção de bateria. Cada alteração pede confirmação e depois relê o estado no sistema; aqui só é possível desfazer limites definidos pelo próprio Mingji. |
| Ordem dos apps | Em Settings › App management › App order, ordene por nome ou, dentro de cada grupo, por data de instalação, desativação ou desinstalação, do mais recente ao mais antigo ou o contrário. Apps com data desconhecida aparecem por último. |
| Exportar um app | Nos detalhes de um app, exporte os registros desse app: o mesmo arquivo de Settings › Logs › Export logs, com `summary.md` (os totais do período em uma tabela, com uma tabela por tipo de dado e uma dos motivos de início de processos) e `app/profile.json` (o que o telefone informa sobre o app). |

### Monitoramento e registros

| Recurso | O que você pode fazer |
| --- | --- |
| Lista de autorização do monitoramento | Escolha os apps que não serão monitorados em **Settings › Monitoring › Monitoring allowlist**. O Mingji não cria novos registros deles e oculta os salvos. Ao remover um app, eles voltam a aparecer. A atividade do período excluído não é recuperada. |
| Notificações | Durante o monitoramento, uma notificação mostra o tempo decorrido e um botão para interromper. Você pode desativá-la em **Settings › Notifications**. Ao interromper, o Mingji espera o monitor terminar; se isso não for confirmado em 30 segundos, o cartão explica o motivo e oferece **End anyway**. Com **Show summary**, ela mostra **os acessos da sessão e quantos foram em segundo plano**, sem nomes de apps. Com **Attention alerts**, você recebe um aviso quando surge um novo item que precisa de atenção, uma vez por app e por item em cada sessão. Com o registro de domínios ativado, uma notificação de registro de domínios também fica visível, mostra o estado atual (registrando ou pausado) e permite interromper o registro; a opção aqui não a afeta. |
| Exportação de registros | Em **Settings › Logs › Export logs**, salve os registros de um período escolhido em um ZIP: os registros um a um, as sessões de monitoramento, as tabelas originais e um `summary.md` com os totais e os motivos de início de processos. |

## Gerenciar apps

Os apps são agrupados pela origem da instalação. Abra os detalhes de um app para consultar sua atividade e decidir se quer fazer alguma alteração. Você inicia as ações de gerenciamento. Depois de cada alteração, o Mingji consulta novamente o estado no Android para confirmar que ela entrou em vigor. Se o Android recusar a alteração, o Mingji mostra o motivo.

<p align="center">
  <a href="../images/app-disable.en.png"><img src="../images/app-disable.en.png" width="250" alt="Demonstração no site da confirmação de desativação de um app" /></a>&nbsp;
  <a href="../images/app-delete.en.png"><img src="../images/app-delete.en.png" width="250" alt="Demonstração no site da confirmação de desinstalação e do aviso sobre o backup" /></a>&nbsp;
  <a href="../images/app-restore.en.png"><img src="../images/app-restore.en.png" width="250" alt="Demonstração no site das opções para restaurar um app desinstalado ou descartar o backup" /></a>
</p>

| Ação | O que acontece |
| --- | --- |
| Permissões | Ative ou desative permissões individualmente em **Permissions**, nos detalhes do app. A opção **Manageable permissions** desativa de uma vez todas as permissões. Ao reativar a opção, apenas as permissões desativadas pelo Mingji são restauradas. As permissões bloqueadas pelo sistema aparecem como somente leitura. Uma permissão que o sistema concede junto com outra (conceder a localização precisa também concede a aproximada) aparece como “Granted through its group”; o interruptor dessa linha altera apenas a concessão explícita. Os controles abaixo, em System switches, desativam ou reativam operações do app uma a uma; alguns sistemas não permitem que o shell altere essas operações, e o controle então avisa que não foi possível desativá-la. |
| Visão geral das permissões | Em Settings › App management › Permission overview, veja por grupo de permissões quais permissões os apps deste telefone declaram e quantas estão concedidas. É somente leitura; abra um app para alterar permissões na própria página dele. |
| Acesso especial | Em Settings › App management › Special access aparecem, para exibir sobre outros apps, modificar configurações do sistema, acesso a todos os arquivos e acesso ao uso, os apps definidos explicitamente: os permitidos um a um, os recusados ou ignorados apenas contados. É somente leitura — isso se muda nas configurações do próprio sistema — e o que o telefone não informa aparece à parte. |
| Alterações feitas aqui | Em Settings › App management › Changes made here aparecem as alterações feitas pelo Mingji que o sistema ainda informa como ativas, uma por linha: permissões desativadas, acesso especial desativado, bucket de standby Restrito e isenção de bateria removida; Restore devolve uma delas ao estado anterior. As regras de rede são restauradas em Network access. |
| Acesso à rede | Em dispositivos compatíveis, bloqueie ou restaure o acesso à rede de um app com o firewall do Android, sem ocupar a vaga de VPN. O controle fica bloqueado e mostra o motivo quando o app compartilha um UID com outros apps, quando outra ferramenta definiu a regra ou quando o Mingji não consegue confirmar que apenas aquele app será afetado. |
| Desativar ou ativar | O app é desativado só para o usuário atual; o app e seus dados são preservados. Você pode reativá-lo em **Apps › Disabled**. Apps desativados têm um selo com um floco de neve. |
| Reativado | Se o Mingji detectar que um app que desativou está ativo de novo, **Re-enabled** aparece na lista e nos detalhes do app. A linha do tempo registra a hora da detecção. Ative **Settings › App management › Disable again when re-enabled** para que o Mingji desative o app de novo. |
| Desinstalar um app que você instalou | Digite o nome completo do pacote para confirmar. O Mingji salva uma cópia do APK base e dos APKs divididos, se houver, antes de desinstalar. Você pode tentar reinstalar o app em **Apps › Uninstalled**. Cada backup registra o pacote, a versão, o certificado de assinatura e o SHA-256 de cada APK; a restauração confere todos eles, e um backup feito por um Mingji mais antigo ou alterado depois não é instalado. **A desinstalação apaga os dados do app. O backup contém apenas os arquivos de instalação.** |
| Desinstalar um app pré-instalado | Ative **Allow uninstalling preinstalled apps** em **Settings › App management** para desinstalar apps pré-instalados compatíveis apenas para o usuário atual; a cópia de fábrica e os dados são preservados e podem ser restaurados em Apps › Uninstalled. Só com o **Expert mode** ligado aparece “Desinstalar para todos os usuários…” no fim da página: o pacote compartilhado é removido, os dados de todos os usuários e perfis de trabalho são apagados e não dá para desfazer no aparelho (o backup cobre só o usuário atual). A confirmação mostra o escopo e pede o nome do pacote. |

Em **Settings › App management**, o campo **Runs as** mostra com qual identidade cada ação é executada. Com acesso root ou com o Shizuku iniciado como root, as ações de desativar e ativar apps, desinstalar e restaurar apps pré-instalados são executadas como root. Assim, o Mingji pode alterar apps do sistema que o celular não deixa o usuário shell modificar. Com a depuração sem fio ou por rede, essas ações são executadas como usuário shell. Se o celular bloquear uma alteração em um app do sistema, o Mingji mostra o motivo. O shell desinstala e restaura os apps que você instalou. Desinstalar afeta apenas o usuário atual. Uma cópia no perfil de trabalho ou no segundo espaço permanece instalada.

Os componentes essenciais do sistema são protegidos por padrão. Alterar um componente do qual o celular depende pode afetar funções do sistema. O Mingji mostra um aviso antes dessas alterações.

## Como o Mingji vê atividades em segundo plano sem root?

Enquanto os apps estão em execução, o Android fornece registros de acesso a permissões, tabelas de conexões, rastreamentos do sistema e registros de eventos. O monitor do Mingji lê os sinais disponíveis como **usuário shell**. O app organiza os sinais com base em regras e os armazena em um banco de dados no celular. O monitoramento não injeta código em outros apps. Para desativar ou desinstalar apps, revogar permissões ou bloquear o acesso à rede, você precisa iniciar a ação na seção de gerenciamento de apps.

<p align="center"><img src="../images/how-it-works.en.png" alt="Os apps geram sinais do sistema Android. O monitor do Mingji os lê como usuário shell. O app organiza e guarda os registros no celular. O registro opcional de domínios recebe consultas DNS por uma VPN local." width="900" /></p>

| Origem dos sinais | O que o Mingji pode ver |
| --- | --- |
| Registros de acesso a permissões (AppOps) | Qual app usou uma permissão e quando, além do histórico mantido pelo Android. |
| Tabelas de conexões | Os endereços aos quais os apps se conectaram. Por padrão, é feita uma amostragem a cada cinco segundos. |
| Rastreamentos do sistema (Perfetto) | Chamadas identificáveis a serviços do sistema e tráfego por conexão quando o sistema oferece suporte. |
| Registros de eventos | Quando um processo foi iniciado e o motivo que o Android registrou. |

### Quatro formas de conexão

| Método | Indicado para | Primeira configuração | Após reiniciar o celular |
| --- | --- | --- | --- |
| **Depuração sem fio** (recomendada) | A maioria dos celulares, sem root nem computador | Conectar ao Wi-Fi e digitar um código uma vez no celular | O pareamento permanece. Wi-Fi e depuração sem fio precisam estar ativos |
| **Depuração por rede** | Celulares com uma porta ADB já aberta | Localizar ou digitar a porta e autorizar no Android se solicitado. Sem código | O celular precisa abrir a porta de novo |
| **Shizuku** | Quem já usa o Shizuku | Iniciar o Shizuku e autorizar o Mingji | O Shizuku precisa estar em execução |
| **Root** | Celulares com root | Autorizar o Mingji no gerenciador de root | Funciona enquanto a autorização for válida |

Os quatro executam o monitor como usuário shell. Apenas com root, ou com o Shizuku iniciado como root, as ações de gerenciamento acima são executadas como root.

> **Segurança da depuração por rede:** o Mingji se conecta apenas ao endereço local do celular e nunca abre uma porta por você. Uma porta aberta com `adb tcpip` ou similar costuma ficar acessível a outros dispositivos da mesma rede. Use apenas em redes confiáveis, não aceite pedidos de depuração desconhecidos e feche a porta quando não precisar dela.

O **registro opcional de domínios** usa uma VPN local para receber consultas DNS e só as encaminha sem alterações aos servidores DNS da rede atual quando o Android permite DNS sem criptografia. O restante do tráfego segue direto para o destino. O registro de domínios ocupa a vaga de VPN do sistema. Se o Android informar que o DNS privado está criptografando consultas (inclusive quando o modo Automático o ativou) ou houver um provedor configurado (modo Estrito), o Mingji retira sua VPN de DNS e deixa o resolvedor do sistema Android resolver os nomes, em vez de rebaixá-los para DNS sem criptografia; o registro é retomado automaticamente quando a rede deixa de exigir criptografia. O DNS criptografado dentro de um app (como DoH) fica fora do alcance do registro. Enquanto estiver ativado, a notificação mostra o estado atual e um botão de parar. O registro é ativado de novo após reiniciar o celular ou atualizar o Mingji, se o sistema deixar o Mingji iniciar na inicialização (em alguns sistemas, como o ColorOS, é preciso permitir na inicialização automática); não quando a permissão de VPN foi revogada ou outro app ocupa a vaga de VPN.

## Baixar e iniciar o monitoramento

1. Em um celular ARM64 com Android 11 ou posterior, baixe e instale o APK em [GitHub Releases](https://github.com/libai4hao/Mingji/releases/latest).
2. Na primeira vez que abrir o Mingji, escolha um modo de inicialização. Para usar a depuração sem fio, que é o modo recomendado, conecte-se ao Wi-Fi e siga a configuração para permitir notificações e ativar as opções do desenvolvedor. Digite na notificação do Mingji o código de pareamento de seis dígitos que o Android exibe. Se não puder usar a notificação, toque em “Can’t type in the notification?” na etapa 3 e digite o código em tela dividida, em uma janela pequena ou pelo bloco das Configurações rápidas. Se já houver uma porta ADB aberta, você também pode escolher a depuração por rede.
3. Na tela **Monitor**, toque em **Start monitoring**. Uma notificação persistente aparece durante o monitoramento. Você pode interrompê-lo pela notificação ou pelo app.

<p align="center">
  <a href="../images/pairing-split.en.png"><img src="../images/pairing-split.en.png" width="196" alt="Outras formas de parear: tela dividida ou janela pequena" /></a>&nbsp;
  <a href="../images/pairing-tile.en.png"><img src="../images/pairing-tile.en.png" width="196" alt="Outras formas de parear: bloco das Configurações rápidas" /></a>
</p>

Após uma reinicialização do celular, uma atualização do Mingji ou uma interrupção do serviço de depuração, o Mingji tenta retomar a mesma sessão quando a conexão escolhida está disponível e de novo quando você volta ao app. Se o cartão exibir **Monitoring interrupted**, restabeleça a conexão e toque em **Resume**. O tempo de interrupção não conta como tempo de monitoramento.

Se o monitor parar com a depuração por rede, o Mingji tenta a última porta usada ou procura novamente uma porta local para retomar a sessão. O cartão avisa quando não há porta ou quando é preciso autorizar.

Ao usar a depuração sem fio, ative também a depuração USB: sem ela, o Android pode desativar o serviço de depuração quando o Wi-Fi cair e encerrar o monitoramento. **Settings › Connection › Backup connection** vem desativado e serve apenas para celulares cujo sistema já oferece uma porta ADB restrita ao aparelho. O Mingji verifica e reutiliza essa porta, sem abrir outra.

**Se tiver problemas:** se o pareamento ou a conexão com a depuração sem fio falhar, toque em “Copy pairing diagnostics” na tela de pareamento; os ZIPs de log exportados também incluem `diagnostics/pairing.log` e `diagnostics/monitor.txt` (sem registros de monitoramento). Se o sistema recusar uma ação de gerenciamento, a tela mostra o motivo retornado, e a solicitação e a saída completas ficam em Settings › App management › Management log e em `raw/user_actions.csv` de uma exportação. Anexe esses diagnósticos ao relatar um problema e remova antes o que você não quiser compartilhar.

## Privacidade e limites

- **Os registros ficam no celular.** O Mingji não usa contas e não envia os registros de monitoramento. O app pode verificar se há atualizações no GitHub. Se você escolher atualizar, o app baixa o APK e verifica o tamanho do arquivo, o hash SHA-256 e a assinatura. A verificação de atualizações pode ser desativada.
- **Os registros descrevem atividades e conexões.** O Mingji pode mostrar que uma permissão foi usada ou que um acesso foi negado. Ele não consegue ver mensagens, senhas nem o conteúdo do tráfego de rede.
- **A cobertura depende do sistema.** Conexões curtas podem terminar entre duas amostras. Ações como a leitura direta de arquivos podem não produzir um sinal utilizável. A medição do tráfego por conexão exige Android 14 ou posterior e precisa de suporte do sistema. Para reduzir alertas incorretos, o Mingji deixa de fora algumas atividades que não consegue confirmar.
- **A visão geral e a classificação contam de formas diferentes.** A visão geral é complementada pelas contagens por intervalo mantidas pelo Android e pode abranger um período anterior ao monitoramento. A classificação conta apenas os registros individuais do Mingji. Em sessões com mais de 30 dias, a visão **Session** e o resumo da notificação contam só os 30 dias mais recentes que ainda estão guardados, o mesmo intervalo de **30 days**.
- **Os registros são mantidos por 30 dias.** Os dados de monitoramento mais antigos são removidos conforme a janela avança; o que você fez nos apps é mantido. Exportações, visão geral e classificação cobrem essa janela.
- **O monitoramento consome mais bateria.** O consumo depende da atividade dos apps. Quando não precisar mais do monitoramento, interrompa-o pela notificação.

## Compilar a partir do código-fonte

Você precisa do JDK 17 e do Android SDK.

```sh
cd code
./gradlew :app:assembleDebug
```

As categorias de monitoramento, as regras de alerta e os apps protegidos são configurados no [diretório de regras](../../code/app/src/main/assets/rules/). Veja [CONTRIBUTING.md](../../CONTRIBUTING.md) para conhecer a organização do código e os passos para contribuir.

## Contribuições e licença

Issues e pull requests são bem-vindos. Relate problemas de segurança em caráter privado de acordo com as orientações em [SECURITY.md](../../SECURITY.md).

O Mingji é distribuído sob a [licença Apache 2.0](../../LICENSE). Os componentes de terceiros e suas licenças estão listados em [NOTICE](../../NOTICE). Use o Mingji em dispositivos que você possui ou tem autorização para usar.

## Histórico de estrelas

<a href="https://www.star-history.com/#libai4hao/Mingji&amp;Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=libai4hao/Mingji&amp;type=Date&amp;theme=dark" />
    <img alt="Gráfico do histórico de estrelas do Mingji no GitHub" src="https://api.star-history.com/svg?repos=libai4hao/Mingji&amp;type=Date" />
  </picture>
</a>

<div align="center">

**Se o Mingji ajuda você a entender o que seus apps fazem, dê uma ⭐ no GitHub.**

</div>

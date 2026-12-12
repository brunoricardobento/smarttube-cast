# SmartTube Cast

**SmartTube Cast is an unofficial SmartTube fork that lets your phone send videos to screens that can't run
SmartTube: a classic Chromecast or an Android TV without the app (DLNA players are planned).**

> **Fork não oficial.** Não tem ligação ao [SmartTube](https://github.com/yuliskov/SmartTube) nem ao seu autor, nem
> ao YouTube ou à Google. Instala-se ao lado do SmartTube oficial e não o substitui. Problemas desta versão: aqui,
> não no repositório do SmartTube.
>
> *Unofficial fork of [SmartTube](https://github.com/yuliskov/SmartTube) that adds a Cast button: the phone sends
> the video to a Chromecast (v2 or newer) or an Android TV, H.264 up to 1080p60, with a control panel, subtitles,
> SponsorBlock and per-device quality. Not affiliated with SmartTube, YouTube or Google. APKs on the Releases page
> (arm64-v8a for most phones). MIT licensed.*

[![Apoiar no Ko-fi / Support on Ko-fi](https://ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/brunoricardobento)

O SmartTube com um botão **Transmitir**: descarrega o vídeo para uma cache temporária, junta a imagem e o som sem
descodificar, serve o resultado na rede local e envia-o para um Chromecast (v2 ou mais recente) ou para uma Android TV.

Não é um fork que se mantém à mão: cada compilação parte do código original do SmartTube, acrescenta ficheiros novos e
aplica um patch de **5 linhas**.

## O que está aqui

| Pasta | O quê | Colide com o SmartTube? |
|---|---|---|
| `castbridge/` | Módulo Android à parte: escolha dos fluxos, cache, junção MP4, servidor HTTP, envio Cast | Não (módulo novo) |
| `overlay/` | Ficheiros novos copiados para dentro do SmartTube: `CastController` (cola com o leitor), `CastAction` (o botão), manifestos das variantes | Não (só ficheiros que o SmartTube não tem; o script para se algum passar a existir) |
| `patches/smarttube-cast.patch` | As 5 linhas: incluir o módulo, registar o controlador, pôr o botão no leitor | Só se o SmartTube mexer nessas linhas |
| `scripts/build.sh` | Vai buscar o SmartTube, junta tudo, compila e entrega os APK | |
| `.github/workflows/build.yml` | Todos os dias: se houver versão nova do SmartTube, compila e publica | |

O patch:

```
settings.gradle         include ':castbridge'
common/build.gradle     api project(':castbridge')
PlaybackPresenter.java  mEventListeners.add(new CastController());
VideoPlayerGlue.java    putAction(new CastAction(context));
                        adapter.add(mActions.get(R.id.action_cast));   (só com Google Play)
```

O script também acrescenta (no fim do `build.gradle`, sem conflito possível) um identificador próprio, `.cast`, para a
app se instalar **ao lado** do SmartTube oficial em vez de o substituir. Ao nome da app junta "Cast".

## Como funciona

1. **Escolher os fluxos.** Da lista de formatos que o SmartTube já recebeu, escolhe a imagem pela qualidade escolhida para
   o aparelho ligado (por defeito "Chromecast v2": H.264 até 1080p a 30 fps, ou 720p60 em vídeos a 60 fps, que no
   YouTube só têm 720p/1080p a 60; também 720p30, 720p60 ou 1080p60) e som AAC (de preferência o itag 140, na língua original). Só H.264. Sem par adaptativo, recorre ao ficheiro único de baixa
   qualidade (itag 18). Formatos SABR não têm endereço direto e ficam de fora.
2. **Índice.** Descarrega só o início de cada faixa (ftyp + moov + sidx: alguns KB). O `sidx` diz onde começa cada
   fragmento e quanto dura.
3. **Plano do MP4 junto.** Com os dois índices, calcula o ficheiro final antes de descarregar qualquer fragmento:
   `ftyp`, `moov` com as duas faixas, um `sidx` para saltar no tempo e os fragmentos das duas faixas intercalados por
   tempo. Cada fragmento vai tal e qual; mudam só uns bytes dos cabeçalhos (número da faixa, sequência), nunca um
   tamanho. Por isso o servidor sabe o tamanho total e responde a qualquer pedido de bytes (avançar e recuar no tempo).
4. **Cache.** Os fragmentos descarregam-se em pedaços para `cache/castbridge/`, até 90 s à frente do que a TV está a
   ler. Um pedido da TV que ainda não está em cache passa à frente da fila. Acima de 400 MB, sai primeiro o que já
   ficou para trás. Ao trocar de vídeo ou parar de transmitir, a pasta é apagada.
5. **Servidor.** HTTP/1.1 no telemóvel (porta 8090 se estiver livre), com pedidos de bytes, keep-alive, CORS e os
   cabeçalhos DLNA. O endereço leva um token aleatório.
6. **Cast.** Abre o recetor padrão do Chromecast (Default Media Receiver) com o endereço local, o título, o canal e a
   capa. Enquanto transmite, o leitor do SmartTube fica em pausa e passa a ser o comando: reproduzir e pausar, saltar
   no tempo e as teclas de volume. Quando o vídeo acaba na TV, o SmartTube passa ao seguinte e envia-o também.
7. **Ecrã do leitor.** Painel opaco (em baixo na vertical, à direita na horizontal) com título, play/pausa, -10 s / +10 s,
   gosto/não gosto/canal, HQ (lista de qualidade), CC (legendas na TV, WebVTT servido pelo telemóvel; a língua fica guardada)
   e uma barra de progresso com a posição da TV. As teclas de volume controlam o volume da TV em todos os ecrãs, e nos outros
   ecrãs aparece "A transmitir · voltar ao vídeo" (o leitor
   do SmartTube fica parado durante o cast, os controlos dele seguem o telemóvel). Enquanto transmite, o vídeo do telemóvel fica tapado pela capa e por "A transmitir para …";
   o leitor local só acerta a posição com a da TV quando os controlos estão à vista (e ao parar de transmitir).
   Em telemóveis e tablets (ecrã tátil, não TV), o botão Transmitir aparece também no canto superior direito, e as
   duas filas de botões encolhem o espaçamento até caberem na largura do ecrã; na vertical, a qualidade e a hora à
   direita da primeira fila ficam escondidas. Tudo isto está em `CastPlayerUi`, que encontra as vistas do SmartTube
   pelo nome; se uma versão futura mudar o layout, simplesmente não ajusta. Na TV, o aspeto não muda.
8. **Segundo plano.** Enquanto há sessão Cast, um serviço com a notificação "A transmitir para …" mantém a app a
   servir o vídeo com o ecrã desligado ou noutra app (`CastKeepAliveService`, com bloqueio parcial do CPU). A
   notificação mostra o título, tem "Parar de transmitir" e, ao tocar, reabre o leitor nesse vídeo (abre o link do
   YouTube na própria app). A capa do leitor mostra também o que a TV recebe (ex.: "Na TV: 1080p30 H.264 + AAC").
9. **Barras do sistema.** No primeiro arranque num telemóvel ou tablet, `CastStartupProvider` desliga uma vez o
   "Modo de ecrã completo (sem barras do sistema)" do SmartTube, para a barra do Android ficar visível. Quem o voltar
   a ligar nas definições fica com ele ligado. Na TV não mexe.

**Assinatura.** Os APKs são compilados em release e assinados com a chave própria do projeto, guardada só nos
segredos do repositório (`SIGNING_KEY` = o ficheiro .p12 em base64, `KEY_STORE_PASSWORD`, `KEY_PASSWORD`, `ALIAS`).
Sem esses segredos a compilação falha de propósito: nunca se publica com uma chave de teste partilhada. A chave e
a palavra-passe têm de ficar guardadas fora do git (a pasta `signing/` está no `.gitignore`); sem elas não há
atualizações que instalem por cima.

**Qualidade na TV** (botão do painel, que mostra a resolução em uso, p. ex. "1080p60"; ou toque longo no botão
Transmitir). O interruptor do modo DASH e quatro resoluções H.264, as únicas vistas a funcionar: 720p30, 720p60,
"1080p30 ou 720p60" (Chromecast v2, recomendado, a azul) e 1080p60; a atual com ✓. A escolha fica guardada **por
aparelho Cast** (pelo nome). Na primeira transmissão para um aparelho novo pergunta uma vez, antes de enviar o vídeo;
fechar sem escolher fica no recomendado. Mudar durante o cast reenvia o vídeo do ponto onde a TV está. O diagnóstico
(o que o YouTube deu a cada cliente) já não está em menu nenhum: abre-se sozinho quando a TV fica pelos 360p.

## Configurar no GitHub

1. Cria um repositório com estes ficheiros (branch `main`).
2. **Chave de assinatura** (uma vez; guarda-a bem: sem a mesma chave, as atualizações não se instalam por cima), por
   exemplo com o `keytool` do Java:
   ```
   keytool -genkeypair -v -keystore smarttube-cast.jks -alias cast -keyalg RSA -keysize 4096 -validity 36500
   ```
   (um `.p12` PKCS#12 também serve). Guarda-a fora do git: `signing/`, `*.jks`, `*.p12` estão no `.gitignore`.
3. Em *Settings → Secrets and variables → Actions*, cria:
   - `SIGNING_KEY`: o ficheiro da chave em base64 (`base64 -w0 smarttube-cast.jks`)
   - `KEY_STORE_PASSWORD`, `ALIAS` (`cast`), `KEY_PASSWORD`
4. *Actions → Build SmartTube Cast → Run workflow*. Depois disso corre sozinho todos os dias e publica cada versão nova
   do SmartTube como *release* `st-<versão>`.

Sem a chave, a compilação falha de propósito: nunca publica APKs assinados com uma chave partilhada.

## Quando o patch falhar

A tarefa abre uma *issue* "o patch precisa de ajuste". Para corrigir:

```
SKIP_GRADLE=1 scripts/build.sh latest        # prepara o código em build/SmartTube e mostra onde falhou
```

Vê o que o SmartTube mudou à volta das linhas do patch, põe as 5 linhas no sítio novo dentro de `build/SmartTube` e
regenera o patch:

```
cd build/SmartTube && git diff -- settings.gradle common/build.gradle \
  common/src/main/java/com/liskovsoft/smartyoutubetv2/common/app/presenters/PlaybackPresenter.java \
  smarttubetv/src/main/java/com/liskovsoft/smartyoutubetv2/tv/ui/playback/other/VideoPlayerGlue.java \
  > ../../patches/smarttube-cast.patch
```

(O patch tem de ficar byte a byte igual aos ficheiros do SmartTube, alguns com fim de linha CRLF: o `.gitattributes`
impede o git de o converter.)

Se a compilação falhar no `CastController`, é porque o SmartTube mudou uma interface que ele usa. O erro fica num
ficheiro nosso, não num conflito.

## Limites conhecidos

- **Diretos** não são suportados: não têm `sidx`.
- **SABR:** o cliente principal do SmartTube (TV) recebe cada vez mais vídeos só em SABR, o protocolo próprio do
  YouTube, sem endereços diretos; aí só sobra o ficheiro de 360p. `CastFormatFallback` pede então o mesmo vídeo aos
  outros clientes que o próprio SmartTube usa (Samsung TV, Android VR, TV antigo, iOS, Safari, web móvel) e fica com
  o primeiro que tenha endereços diretos, descarregando com o User-Agent desse cliente. Se nenhum tiver, avisa e
  transmite os 360p.
- **Nada acima de 1080p.** Os clientes do YouTube que dão endereços diretos (precisos para o cast) param em 1080p;
  testado num Chromecast com Google TV numa TV 4K: nunca passou de 1080p60. Só o H.264 funcionou (AV1 e VP9 não);
  por isso a lista só oferece H.264 até 1080p60. O caminho VP9/WebM em DASH ficou no código, mas não está na lista.
- **Sem notificação do Cast** por agora: com o targetSdk 34 das variantes do SmartTube, a notificação da biblioteca
  Cast 21.3 falharia no Android 14. A 21.4+ resolve, mas precisa de uma `androidx.core` mais recente do que a que o
  SmartTube impõe (1.9).
- Precisa de **Google Play** e de Android 5+ no telemóvel: em aparelhos sem Play (Fire TV) o botão não aparece.
- **DLNA**: o servidor já entrega um MP4 único com os cabeçalhos DLNA, mas falta o envio (descoberta SSDP + comandos
  AVTransport). É o próximo passo: um `MediaRouteProvider` para as TVs DLNA aparecerem na mesma lista.
- O SmartTube passa a usar `androidx.media` 1.6.0 (pedida pela biblioteca Cast) em vez de 1.2.0: confirmar que o
  leitor normal continua bem.

## Línguas

Os textos do cast (36 frases, `castbridge/src/main/res/values-*/strings.xml`) estão nas mesmas línguas do SmartTube
oficial: inglês (base), português europeu e do Brasil e mais 46. Fora o português, as traduções foram feitas por IA
e não foram revistas por falantes nativos; correções são só editar o ficheiro da língua. O relatório de diagnóstico
(o que o YouTube deu a cada cliente) é técnico e fica em português.

## Testar

- [x] Compila (GitHub Actions)
- [ ] Login e recomendações funcionam na app compilada
- [x] O botão aparece no leitor, abre a lista de dispositivos e liga ao Chromecast v2
- [ ] Telemóvel: botão no canto superior direito; botões cabem na horizontal e na vertical
- [ ] Durante o cast o vídeo do telemóvel fica tapado pela capa (sem imagens a mudar)
- [ ] O vídeo começa na TV a partir do ponto onde estava no telemóvel
- [ ] Pausa, retoma, avança e recua (e um salto grande para o fim)
- [ ] Volume pelas teclas do telemóvel
- [ ] Vídeo seguinte (fim do vídeo e escolha manual) passa para a TV
- [ ] Parar de transmitir: o telemóvel retoma no ponto onde a TV ia; a pasta da cache fica vazia
- [ ] O mesmo numa Android TV / Google TV
- [x] Modo DASH ligado por defeito: sem engasgos no Chromecast
- [x] Android TV 4K (Chromecast com Google TV, DIGI R2A): só H.264 funciona, até 1080p60; acima de 1080p o YouTube não dá
- [ ] Pergunta da qualidade na primeira ligação a um aparelho novo; cada aparelho lembra-se da sua

## Licença

O código deste repositório (`castbridge/`, `overlay/`, `patches/`, `scripts/`) está sob a licença MIT
([LICENSE](LICENSE)). Os APKs incluem o SmartTube, © 2020-present yuliskov, também MIT
([LICENSE-SmartTube](LICENSE-SmartTube)), e as bibliotecas Google Cast / Play services, sob os termos da Google.

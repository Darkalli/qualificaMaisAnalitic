# Guia técnico — Qualifica Mais Analitic

[Voltar ao README](../README.md)

Referência de configuração, API, importação e testes.

## Estrutura

- `com.controlers`: controllers REST de pessoa, curso, turma, presença e inscrição. Somente `AddressController` ainda não possui rotas.
- `com.services`: operações de cadastro, atualização, consulta e exclusão usadas pelos controllers, incluindo `RegisterService` para inscrição de pessoas em cursos existentes.
- `com.dtos` e `com.mappers`: entradas dos serviços e atualização parcial com MapStruct.
- `GoogleSheetsReader`: autentica com OAuth e lê a planilha com acesso somente de leitura.
- `RegisterSheetMapper`: identifica as colunas pelo cabeçalho e converte cada linha em `Register`, incluindo `Person` e seu `Address`.
- `RegisterCollectionService.collect()`: coordena a leitura e retorna `SheetImportResult`.
- `RegisterImportService.importRegisters()`: coleta a planilha e encaminha as linhas válidas para persistência.
- `RegisterPersistenceService`: grava o lote em uma transação, reutiliza a pessoa por CPF e resolve o curso pelo ID do catálogo.
- `PersonRepository`: consulta pessoas por CPF normalizado.
- `RegisterRepository`: consulta inscrições por ID ou pelo CPF da pessoa e ID do curso.
- `RegisterCollectionScheduler`: executa a importação periódica e registra o resumo, as divergências e os erros no log.
- `SheetImportResult`: contém `registers` válidos, `errors` com o número da linha e a primeira falha encontrada nela, e `ignoredRows` para linhas vazias.
- `SheetsProperties`: recebe a configuração local da coleta, compartilhada pelo Spring e pelo Quickstart.
- `SheetsQuickstart`: permite executar a coleta pela IDE sem iniciar o Spring/PostgreSQL.

A chamada `collect()` e o Quickstart continuam retornando objetos em memória, sem gravar. A chamada `importRegisters()` e o agendamento gravam no banco. Os IDs de `Register`, `Person` e `Address` são gerados pelo banco ao inserir.

## API HTTP

### Login e renovação de sessão

`User` é o usuário de acesso, separado de `Person` (cadastro de alunos). Possui `username`, senha com hash BCrypt e perfil `AGENT` ou `ADMIN`. Os dois perfis têm exatamente as mesmas permissões, inclusive cadastrar outros usuários. O Spring recebe `ROLE_AGENT`/`ROLE_ADMIN`; restrições futuras podem ser acrescentadas no `SecurityConfig` ou com `@PreAuthorize`, sem alterar a estrutura de usuários.

O primeiro usuário é criado na inicialização somente se `app_user` estiver vazia e `AUTH_BOOTSTRAP_USERNAME`/`AUTH_BOOTSTRAP_PASSWORD` estiverem configurados no ambiente. Também é possível preencher `app.auth.bootstrap.username` e `app.auth.bootstrap.password` no arquivo local ignorado pelo Git. Remova essas configurações após o primeiro cadastro. Não há senha padrão nem cadastro público; reiniciar a aplicação não redefine usuários existentes. O perfil inicial é `ADMIN`, com as mesmas permissões de `AGENT`.

Nome de usuário: 3–64 letras/números/ponto/hífen/sublinhado, normalizado para minúsculas e sem espaços nas extremidades. Senha: mínimo de 8 caracteres e máximo de 72 bytes UTF-8, sem normalização. A senha não é retornada pela API.

| Método | Rota | Autenticação e resultado |
| --- | --- | --- |
| POST | `/api/auth/login` | Pública. Recebe `username` e `password`; retorna token, tipo `Bearer`, `expiresAt` UTC e usuário. |
| POST | `/api/auth/refresh` | Bearer atual, sem corpo. Valida a sessão e devolve um token novo com mais 15 dias. O token anterior deixa de funcionar. |
| GET | `/api/auth/me` | Bearer. Retorna `id`, `username` e `role`; não renova o token. |
| POST | `/api/auth/logout` | Bearer, sem corpo. Revoga a sessão atual e retorna 204. Sessões de outros computadores continuam válidas. |
| POST | `/api/auth/register` | Bearer de ADMIN ou AGENT. Recebe `username`, `password` e `role`; retorna usuário sem senha/hash (201). |

Login:

```http
POST /api/auth/login
Content-Type: application/json

{"username":"operador","password":"sua-senha-configurada"}
```

Resposta (valores ilustrativos):

```json
{
  "token": "token-retornado-pela-api",
  "tokenType": "Bearer",
  "expiresAt": "2026-10-17T12:00:00Z",
  "user": {"id": 1, "username": "operador", "role": "ADMIN"}
}
```

Ao ligar o PC e abrir o aplicativo:

1. Recuperar o token guardado no armazenamento seguro do sistema operacional.
2. Enviar `POST /api/auth/refresh` com `Authorization: Bearer <token>`, sem corpo JSON.
3. Se retornar 200, salvar imediatamente o novo token e substituir o antigo; usar o novo nas demais requisições.
4. Se retornar 401, apagar o token local e pedir usuário/senha. Falha de rede ou 5xx não significa credencial expirada: manter o token e tentar novamente.

Cada renovação válida inicia mais 15 dias, sem prazo total fixo para a conta permanecer conectada. Se o aplicativo ficar aberto por vários dias, renovar periodicamente (por exemplo, uma vez por dia); consultas normais não prolongam a validade. No instante exato de expiração, o token deixa de ser aceito, inclusive para renovação. Coordenar uma renovação por vez no cliente: duas renovações simultâneas com o mesmo token não produzem dois tokens válidos. Se a resposta da renovação se perder depois de concluída no servidor, será necessário entrar com senha novamente, pois o token anterior já foi invalidado.

Cadastro de outro usuário autenticado:

```json
{"username":"novo.agente","password":"senha-escolhida-pelo-usuario","role":"AGENT"}
```

Os tokens são valores aleatórios opacos de 256 bits; somente seu hash SHA-256 fica na tabela `auth_session`. A validade e o usuário vêm do banco, portanto a sessão sobrevive ao reinício da API. Não são usados cookies de login nem sessão HTTP; a API aceita somente o header Bearer e exige HTTPS na implantação para proteger senha/token em trânsito. As respostas de login/renovação têm `Cache-Control: no-store`.

O `TokenAuthenticationFilter` popula o contexto do Spring Security a cada requisição; o `AuthService` trava e revalida a sessão ao renovar ou sair. O funcionamento segue a [arquitetura de autenticação do Spring Security](https://docs.spring.io/spring-security/reference/servlet/authentication/architecture.html). No Swagger, use **Authorize** e cole o token retornado; as páginas e a especificação permanecem públicas.

### Rotas de negócio

Após configurar o PostgreSQL conforme as seções seguintes, execute `com.QualificaMaisAnaliticApplication` ou `.\mvnw.cmd spring-boot:run`. O starter web inicia o servidor HTTP; a URL padrão é `http://localhost:8080`, salvo configuração local de porta/contexto. A inicialização também executa as migrações e pode iniciar a coleta agendada. Em um banco novo, use `app.sheets.check-enabled=false` para iniciar com a coleta desativada. Inclua `Authorization: Bearer <token>` nos exemplos abaixo.

As rotas abaixo refletem o código atual. Os segmentos repetidos, como `/api/person/person/{cpf}`, fazem parte do contrato existente. POST e PATCH recebem JSON com `Content-Type: application/json`; as respostas contêm as entidades salvas.

| Método | Caminho | Entrada / comportamento | Sucesso |
| --- | --- | --- | --- |
| POST | `/api/person` | `AddPersonDto`: cadastra pessoa e endereço. | 201 + pessoa |
| PATCH | `/api/person` | `UpdatePersonDto`: identifica pelo campo `Cpf` do JSON e atualiza os campos fornecidos. | 200 + pessoa |
| GET | `/api/person` | Lista pessoas ordenadas por nome e, em empate, ID. | 200 + lista |
| GET | `/api/person/person/{cpf}` | Busca por CPF, aceitando máscara. | 200 + pessoa |
| DELETE | `/api/person/person/{id}` | Exclui pelo ID interno da pessoa. | 204 sem corpo |
| POST | `/api/course` | `CourseDto`: nome, descrição, início e fim. | 201 + curso |
| PATCH | `/api/course` | `UpdateCourseDto`: `courseId` e campos a atualizar. | 200 + curso |
| GET | `/api/course` | Lista cursos. | 200 + lista |
| GET | `/api/course/course/{name}` | Busca um curso pelo nome exato. | 200 + curso |
| DELETE | `/api/course/course/{id}` | Exclui pelo ID do curso. | 204 sem corpo |
| POST | `/api/courseClass` | `AddCourseClassDto`: dia, sessão, horários e `courseId` do curso existente. | 201 + turma |
| POST | `/api/courseClass/courseClass/batch` | `AddCourseClassInBatchDto`: lista `day`, sessão, horários e `courseId`; cadastra todas as aulas em uma transação. | 201 + lista de aulas |
| PATCH | `/api/courseClass` | `UpdateCourseClassDto`: `classId` e campos a atualizar. | 200 + turma |
| GET | `/api/courseClass/courseClass/{courseId}` | Lista turmas de um curso existente. | 200 + lista |
| DELETE | `/api/courseClass/courseClass/{id}` | Cancela a aula pelo ID, preservando o histórico. | 204 sem corpo |
| POST | `/api/presence` | `AddPresenceDto`: `personId`, `courseClassId` e `status`. O curso vem da aula. | 201 + presença |
| PATCH | `/api/presence` | `PresenceUpdateDto`: `personId`, `courseClassId` e novo `status`. | 200 + presença |
| GET | `/api/presence/presence/{personId}` | Lista presenças da pessoa. | 200 + lista |
| GET | `/api/presence` | **Corpo JSON** com `courseId` e `courseClassId`; filtra as presenças. | 200 + lista |
| POST | `/api/register` | `AddRegisterDto`: `personCpf`, `courseOfInterestId` e `registerDate`. | 201 + inscrição |
| GET | `/api/register/register/{cpf}` | Lista inscrições do CPF, aceitando máscara. | 200 + lista |
| GET | `/api/register/register/{cpf}/{courseId}` | CPF e ID do curso no caminho; sem corpo JSON. | 200 + inscrição |
| DELETE | `/api/register` | Corpo JSON com `personCpf` e `courseOfInterestId`; cancela sem excluir a inscrição ou presenças. | 204 sem corpo |
| PATCH | `/api/register/active` | `SearchRegisterDto`: `personCpf` e `courseOfInterestId`; reativa após validar horários. | 200 + mensagem de texto |

A consulta de inscrição por CPF/curso usa duas variáveis obrigatórias no caminho e não recebe corpo; no Swagger, preencha `cpf` e `courseId`. O antigo GET `/api/register` retorna 405; clientes devem usar a nova rota. DELETE `/api/register` e PATCH `/api/register/active` continuam recebendo JSON. A consulta de presenças por aula/curso permanece com corpo em GET, uma limitação separada para clientes de navegador.

### Exemplos de entrada

Pessoa (`POST /api/person`), com valores fictícios:

```json
{
  "fullName": "Pessoa Exemplo",
  "cpf": "012.345.678-90",
  "email": "pessoa@example.com",
  "personalPhone": "(11) 99999-0000",
  "personalPhoneHasWhatsapp": false,
  "address": {"street": "Rua Exemplo", "number": 42, "neighborhood": "Centro"},
  "gender": "FEMALE",
  "education": "HIGH_SCHOOL_COMPLETE",
  "workState": "ONLY_STUDYING",
  "disabilities": ["HEARING"]
}
```

A API usa os nomes dos enums no JSON. A aceitação de descrições e códigos descrita na seção de Sheets pertence ao mapper da planilha. CPF e telefones são normalizados pelos serviços. No PATCH de pessoa, a chave atual é `Cpf` com C maiúsculo, por exemplo `{"Cpf":"01234567890","email":"novo@example.com"}`. Telefones omitidos são preservados; `familyPhone` explicitamente vazio limpa esse contato opcional.

Criar um curso pelo PowerShell e obter seu ID para a planilha:

```powershell
$courseBody = @{
    name = 'Curso Exemplo'
    description = 'Introducao'
    start = '2026-10-01'
    finish = '2026-11-01'
} | ConvertTo-Json
$course = Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/course' -Headers @{Authorization = "Bearer $token"} -ContentType 'application/json' -Body $courseBody
$course.id
```

Turma (`POST /api/courseClass`), substituindo `42` pelo ID retornado no cadastro do curso:

```json
{
  "day": "2026-10-01",
  "session": "Manhã",
  "start": "08:00:00",
  "finish": "10:00:00",
  "courseId": 42
}
```

Na criação, envie `courseId` diretamente; o formato antigo `course: {"id": ...}` não preenche esse campo. ID ausente retorna 400; ID não encontrado retorna 404. O PATCH de aula continua usando `course: {"id": ...}` quando houver troca de curso. Horários usam texto `HH:mm:ss`.

### Aulas em lote

`POST /api/courseClass/courseClass/batch`, com Bearer e `Content-Type: application/json`:

```json
{
  "day": ["2026-10-01", "2026-10-03", "2026-10-05"],
  "session": "Manhã",
  "start": "08:00:00",
  "finish": "10:00:00",
  "courseId": 42
}
```

Substitua `42` por um curso existente. O nome do campo é `day`, embora receba uma lista. Sessão, horários e curso são compartilhados por todas as datas. Sucesso retorna 201 com a lista de aulas salvas, IDs e status `ACTIVE`, na ordem enviada.

- Lista ausente, nula, vazia ou com elementos nulos retorna 400. Também são inválidos datas malformadas, IDs não positivos e início maior ou igual ao fim; sessão é obrigatória e limitada a 255 caracteres.
- Curso positivo inexistente retorna 404.
- Data repetida no lote, aula já existente para o curso/dia ou conflito de horários de uma pessoa inscrita retorna 409.
- O lote é **atômico**: qualquer falha desfaz todas as aulas dessa requisição, mesmo que ocorra depois da primeira data. Aulas existentes antes da requisição são preservadas; não há sucesso parcial.

Cadastro e rollback foram comprovados em H2 e PostgreSQL 18.6 isolados; detalhes da execução estão na seção de testes e em `docs/desenvolvimento/TESTES.md`.

O Swagger fica em `/swagger-ui/index.html`, e a especificação em `/v3/api-docs`. O projeto usa springdoc 3.1.1, da linha compatível com Spring Boot 4 segundo a [documentação oficial](https://springdoc.org/). Os testes verificam a disponibilidade da UI e o schema de criação de aula com `courseId` e horários como strings.

Presença (`POST /api/presence`), usando IDs existentes de pessoa e aula:

```json
{"personId": 7, "courseClassId": 15, "status": "PRESENT"}
```

Os status disponíveis são `PRESENT`, `ABSENT` e `JUSTIFIED`. Criação e atualização identificam a presença por pessoa + aula, sem receber curso/data. O curso é obtido da aula na criação e o dia aparece em `courseClass.day` na resposta. Exemplo de atualização: `{"personId":7,"courseClassId":15,"status":"JUSTIFIED"}`. O GET de listagem recebe `{"courseId":42,"courseClassId":15}`; uma combinação incompatível retorna lista vazia. O DTO de filtro ainda conserva o nome `PresenceByDayAndCourseDto`, mas seu campo atual é `courseClassId`.

`PresenceService` verifica pessoa/aula existentes, inscrição da pessoa no curso da aula e duplicidade na criação; criação e atualização executam em transação. A V1 exige `course_class_id`, sua chave estrangeira e unicidade de pessoa/aula. A atualização altera apenas o status. A coluna `course_id` de presença é preenchida a partir da aula; uma aula com presenças não pode mudar de curso, dia ou horários, preservando os vínculos históricos.

Inscrição (`POST /api/register`), usando pessoa e curso existentes:

```json
{"personCpf":"01234567890","courseOfInterestId":42,"registerDate":"2026-10-01"}
```

O serviço de inscrição normaliza CPF, aceitando máscara e removendo caracteres não numéricos antes de validar 11 dígitos. A consulta singular é `GET /api/register/register/01234567890/42`, sem corpo; retorna 200 com a inscrição ou 404 quando a combinação não existe. CPF/ID inválidos retornam 400. A listagem por CPF continua em `GET /api/register/register/{cpf}`. DELETE `/api/register` recebe `{"personCpf":"01234567890","courseOfInterestId":42}`. POST cria inscrição ACTIVE; DELETE define CANCELED, preservando identidade, data e presenças. Consultas continuam incluindo canceladas. PATCH `/api/register/active` recebe a mesma chave JSON e reativa apenas se não houver conflito de horários; conflito retorna 409 sem alterar o status. Inscrição já ativa retorna 200 com `Estado do registro já está como ativo`; reativação bem-sucedida retorna 200 com `Estado do registro atualizado com sucesso`. Cancelar novamente retorna 204 sem mudar o registro.

Cancelamento e reativação executam em transação: curso com lock de leitura → pessoa com lock de escrita → consulta da inscrição → validação e gravação. Presença e inscrição compartilham a ordem; alterações de aula bloqueiam curso para escrita antes das pessoas. A checagem de horários ignora inscrições canceladas e a própria identidade; a validação de aulas seleciona apenas inscritos ativos. Presença sem inscrição ou com inscrição cancelada retorna 409.

Mudança de CPF/curso na planilha é tratada como nova combinação por decisão do usuário, sem alterar/apagar a inscrição antiga. CPF existente reutiliza pessoa; CPF novo cria pessoa. A mesma combinação não duplica nem reativa inscrição cancelada automaticamente. Novas combinações continuam sujeitas à unicidade e aos conflitos de horário.

### Respostas e limites atuais

As respostas usam as entidades JPA diretamente. Um curso inclui `courseClass`; cada turma inclui seu curso, mas esse curso aninhado omite `courseClass` para evitar recursão no JSON. Ainda não há DTOs específicos de saída nem paginação.

`ApiExceptionHandler` centraliza os erros com `@RestControllerAdvice`; `ApiErrorDto` define o corpo com `status` e `message`. Os serviços usam `EntityNotFoundException` para ausência de registro, `IllegalArgumentException` para entradas inválidas e `ConflictException` para conflitos de negócio. As regras continuam nos serviços.

| HTTP | Situação |
| --- | --- |
| 400 | JSON/corpo inválido, CPF/telefone inválido, identificador obrigatório ausente, horários inválidos ou campo obrigatório nulo. |
| 401 / 403 | Login/token ausente, inválido ou expirado / acesso negado. Atualmente não existem restrições diferentes entre os dois perfis. |
| 404 | Registro solicitado não encontrado, inclusive exclusão de pessoa/curso inexistentes, ou rota inexistente. Listagens vazias continuam retornando 200. |
| 409 | Duplicidade, conflito de horários, presença sem inscrição/em aula inativa, alteração de aula com presenças, vínculos que impedem exclusão ou disputa por bloqueio. Busca singular com vários resultados também retorna 409. |
| 405 / 415 | Método HTTP não permitido / tipo de conteúdo não suportado. |
| 500 | Falha inesperada, com mensagem genérica para o cliente e diagnóstico no log do servidor. |

Exemplo de presença sem inscrição:

```json
{"status":409,"message":"A pessoa não possui inscrição no curso desta aula."}
```

Erros de integridade conhecidos do banco são traduzidos sem expor SQL, valores dos registros ou stack trace na resposta. NOT NULL/CHECK e valores fora do formato/tamanho retornam 400; unicidade e chaves estrangeiras retornam 409. Falha de integridade não reconhecida retorna 500. Os cabeçalhos HTTP do Spring são preservados, inclusive `Allow` no 405. O tratamento dos erros MVC segue a extensão de [ResponseEntityExceptionHandler](https://docs.spring.io/spring-framework/docs/7.0.4/javadoc-api/org/springframework/web/servlet/mvc/method/annotation/ResponseEntityExceptionHandler.html).

Para conferir sem cadastrar dados, execute `GET /api/person/person/123`: a resposta esperada é `400` com `{"status":400,"message":"CPF deve conter 11 dígitos."}`. A suíte `ApiControllerTests` verifica as respostas com serviços e banco; `ApiExceptionHandlerTests` simula falhas inesperadas e de bloqueio.

`ValidationUtils` centraliza campos obrigatórios, IDs positivos, formato básico de e-mail, endereço e datas. Curso exige nome preenchido; nome e descrição aceitam até 255 caracteres, assim como a sessão da aula. As datas do curso são opcionais; quando ambas existem, o fim não pode anteceder o início. PATCH valida a combinação dos valores enviados com os atuais antes de salvar. CPF mantém apenas a limpeza e a exigência de 11 dígitos, sem dígitos verificadores. A busca singular de curso por nome exige que o nome identifique apenas um resultado, embora o banco permita nomes repetidos.

No cadastro de pessoa, endereço exige rua, bairro e número inteiro não negativo; zero é permitido. No PATCH, campos omitidos ou nulos preservam os valores atuais, inclusive o número. O ID do endereço não pode ser trocado. `Address.number` e seu construtor usam `Integer` para que a leitura do JSON preserve a diferença entre zero e omissão. E-mail é validado tanto na API quanto na leitura da planilha; isso não verifica se a caixa postal existe. Cadastro e login recusam senhas acima de 72 bytes UTF-8, inclusive com acentos ou emojis.

Os endpoints de negócio exigem Bearer válido; ADMIN e AGENT têm acesso igual. O endereço é recebido com a pessoa e não possui endpoints independentes. A inscrição direta e a importação compartilham a checagem de horários. Presença exige inscrição no curso da aula; a unicidade pessoa/aula é garantida pela V1.

### Uma aula por curso e dia

No commit `d8fede8`, a criação de `CourseClass` passou a consultar `existsByCourseAndDay(course, day)` e a lançar `IllegalArgumentException` quando encontra uma aula desse curso na mesma data. A regra é por **ID de curso e dia**, independentemente da sessão/horário. Cursos diferentes podem ter aula no mesmo dia, e o mesmo curso pode ter aulas em dias diferentes.

A regra é aplicada no serviço e no banco:

- A edição carrega a aula, combina os valores enviados no PATCH com os salvos e consulta duplicidade excluindo o próprio ID. Reenviar curso/dia da própria aula é permitido; alterar somente curso ou dia também verifica a combinação final antes de modificar campos.
- A V1 cria `UNIQUE(course_id, class_day)` e `NOT NULL` nas duas colunas. O mapeamento JPA declara as mesmas restrições e o Hibernate valida o schema.
- A restrição no banco também impede duplicatas em gravações diretas e simultâneas.
- A V2 exige sessão, início e fim não nulos. A V3 usa `TIME` e exige início anterior ao fim; a data fica somente em `day`. Criação e PATCH validam os valores finais antes de salvar.

`CourseClassServiceTests` e `CourseClassDailyRuleTests` cobrem criação duplicada, cursos/dias diferentes, atualização da própria aula e PATCH parcial conflitante ou permitido. `InitialSchemaMigrationTests` verifica escrita direta, nulos e referências ausentes; `ConcurrentPersistenceTests` verifica duas transações disputando o mesmo curso/dia.

Referências: [`UniqueConstraint` em Jakarta Persistence](https://jakarta.ee/specifications/persistence/3.2/apidocs/jakarta.persistence/jakarta/persistence/uniqueconstraint) e [restrições do PostgreSQL](https://www.postgresql.org/docs/current/ddl-constraints.html).

### Status, reagendamento e concorrência de aulas

Aulas começam com `statusClass: "ACTIVE"`. O PATCH permite `ACTIVE`, `CANCELED` ou `POSTPONED`, por exemplo `{"classId":15,"statusClass":"POSTPONED"}`. Horários usam `HH:mm:ss`; valores iguais, invertidos ou ausentes no cadastro são rejeitados. Não há aula atravessando meia-noite no modelo atual.

O DELETE de aula altera o status para `CANCELED`. A aula e suas presenças permanecem nas consultas. Canceladas/adiadas não contam no conflito de horários e não recebem novas presenças. É possível corrigir o status de uma presença já existente. A unicidade curso/dia continua valendo para aulas inativas.

Criar, reagendar ou reativar uma aula verifica conflitos de todos os inscritos. Aulas com presenças não podem alterar curso, dia ou horários. Uma alteração recusada não salva outros campos enviados no mesmo PATCH. Sem presenças, uma aula adiada pode receber nova data/horário e `ACTIVE` no mesmo PATCH.

Inscrição e presença usam lock de leitura no curso antes do lock de escrita da pessoa. Alterar aula usa lock de escrita nos cursos envolvidos antes de bloquear os inscritos por CPF. Importações bloqueiam todos os cursos por ID e todas as pessoas por CPF, em ordem crescente, mantendo a ordem original no processamento/relatório. Assim, os fluxos coordenam alteração de horários e novas inscrições sem inverter a ordem de aquisição dos bloqueios.

Um CPF novo ainda pode disputar a restrição de unicidade; a transação perdedora reverte integralmente e pode tentar novamente. O scheduler faz nova tentativa no próximo ciclo. Não há retry automático dentro da mesma chamada nem garantia para alterações por SQL externo aos serviços.
## Persistência atual e reimportação

Existe uma pessoa por CPF normalizado e cada `Register` contém a pessoa, uma referência obrigatória a `Course` e a data de inscrição. Cursos diferentes podem reutilizar a mesma pessoa. A identidade da inscrição é a combinação de pessoa e ID do curso (`person_id`, `course_id`); a data não faz parte dessa chave. Renomear um curso não cria outra inscrição, e cursos com nomes iguais continuam distintos pelos IDs. A inscrição direta e a importação chamam `RegisterUtils.hasScheduleConflict()` para novas inscrições, comparando aulas do mesmo dia. Horários encostados são permitidos. A tabela abaixo descreve o comportamento da importação.

| Situação | Comportamento implementado |
| --- | --- |
| CPF ainda não cadastrado | Insere pessoa, endereço, deficiências e inscrição juntos. |
| Mesmo CPF, mesmo curso e mesmos dados | Mantém a inscrição e contabiliza como sem alteração. |
| Mesmo CPF e outro curso | Cria outra inscrição reutilizando a pessoa salva. |
| Mesmo CPF com dados pessoais diferentes | Preserva a pessoa e relata divergências; se o curso for novo, também cria a inscrição com os dados já salvos. |
| Mesmo CPF e mesmo curso, com data diferente | Preserva a inscrição e relata a diferença de data. |
| CPF repetido no mesmo lote | Reutiliza a pessoa criada pela primeira linha e compara as inscrições por curso. |
| Linha corrigida na planilha | Se antes era inválida, processa a pessoa e a inscrição conforme as regras acima. |
| CPF corrigido para outro número | É considerado outra identidade e pode gerar novo cadastro; ainda não há vínculo estável com a inscrição da origem para reconciliar essa correção. |
| Linha removida da planilha | Não exclui o cadastro do banco. |
| ID do curso vazio, nome em texto ou número inválido | Descarta a linha e informa o erro de formato no relatório da coleta. |
| ID válido no formato, mas inexistente no catálogo | Interrompe a persistência e reverte o lote inteiro; corrija o ID antes de reimportar. |
| Nova inscrição com horário sobreposto para a mesma pessoa | Lança erro e reverte o lote inteiro, inclusive se o conflito for com outra linha do lote. Inscrições já salvas permanecem intactas. |

Após a primeira gravação, o banco prevalece sobre a planilha. Divergências ficam no resultado da importação e no log; ainda não existe tela de resolução nem histórico persistido desses conflitos. As restrições `uk_person_cpf` e `uk_register_person_course` impedem duplicatas de pessoa e de inscrição no modelo atual. A ordem das linhas não é usada como identidade. Uma inscrição nova pode contar tanto em `inserted` quanto em `conflicts` quando os dados pessoais recebidos diferem dos salvos.

Linhas inválidas são excluídas pelo mapper e continuam no relatório. As linhas válidas são gravadas em uma única transação: se qualquer gravação falhar, o lote inteiro é revertido, incluindo endereços e deficiências. Não há gravação parcial desse lote. Se duas instâncias tentarem inserir o mesmo CPF simultaneamente, a restrição única pode reverter um dos lotes; a próxima execução relê a planilha e compara os registros já gravados.

O serviço de persistência recebe inscrições com pessoa e endereço novos, com CPF normalizado e sem IDs, produzidos pelo mapper. A referência ao curso deve conter o ID de um curso já cadastrado: a importação não cria nem atualiza cursos. A consulta por CPF espera os 11 dígitos, sem máscara. `AddRegisterDto` e `SearchRegisterDto` também usam `courseOfInterestId` (`Long`).

### Preparar o PostgreSQL

Para uma instalação nova, crie um banco vazio e configure seu acesso no `application.properties` local. O usuário do banco precisa poder executar as migrações. Ao iniciar o Spring, o Flyway aplica V1 (estrutura inicial), V2 (sessão/horários obrigatórios), V3 (horários `TIME` e status da aula), V4 (usuários/sessões de login) e `V5__register_status.sql` (status de inscrição). V5 acrescenta `VARCHAR(32) DEFAULT ACTIVE NOT NULL` com CHECK ACTIVE/CANCELED, preenche as inscrições existentes como ACTIVE e preserva IDs, datas e presenças. V1–V4 permanecem intactas. O Hibernate valida a estrutura (`ddl-auto=validate`).

Em um banco que já tem a V1 consolidada, a V2 preserva dados e IDs, mas exige corrigir previamente aulas com sessão/horários nulos. A migração falha se encontrar esses dados; não preenche valores nem exclui aulas automaticamente. As anotações JPA são `@Column(nullable=false)` nos campos simples; a FK continua em `CourseClass.course`, e a coleção inversa em `Course` usa somente `mappedBy`.

O histórico anterior foi consolidado durante o desenvolvimento, quando seus dados eram descartáveis. A nova V1 não converte bancos com as versões antigas: esses bancos precisam ser recriados de forma explícita. Não use `repair` ou `baseline-on-migrate` para tratar as estruturas como equivalentes. A aplicação não apaga dados automaticamente; `clean-disabled=true` permanece habilitado.

A configuração compartilhada fica em `src/main/resources/application.yaml`; as credenciais continuam no `.properties` local. Todos os enums são persistidos pelo nome. Inscrição, pessoa e endereço têm IDs automáticos. O endereço é gravado por cascata com a pessoa, e o serviço associa a pessoa persistida à inscrição na mesma transação.

Novas alterações devem evoluir com V6 e seguintes, sem modificar migrações já aplicadas.

Para importar usando outro componente Spring, injete `RegisterImportService`:

```java
RegisterImportResult result = registerImportService.importRegisters();
// result.inserted(), result.unchanged(), result.conflicts(), result.errors(), result.ignoredRows()
```

As mensagens de erro SQL do Hibernate são desativadas na configuração padrão porque podem conter CPF e outros valores pessoais. O agendamento informa a classe da falha e tenta novamente no ciclo seguinte.

## Cabeçalho da planilha

Importe [modelo-cadastros.csv](modelo-cadastros.csv) no Google Sheets usando `;` como separador, ou crie as colunas abaixo. A ordem é livre. Colunas extras são ignoradas; cabeçalhos reconhecidos duplicados geram erro.

| Coluna | Campo | Formato |
| --- | --- | --- |
| Nome completo | `fullName` | Texto |
| Nome social | `socialName` | Texto opcional; a coluna também pode ser omitida |
| CPF | `cpf` | 11 dígitos ou `000.000.000-00` |
| E-mail | `email` | Texto |
| Contato com WhatsApp | `personalPhone` | Telefone pessoal obrigatório com DDD, com ou sem WhatsApp |
| O contato informado possui WhatsApp? | `personalPhoneHasWhatsapp` | `Sim` ou `Não`, obrigatório; também aceita `true` ou `false` |
| Contato de familiar | `familyPhone` | Telefone com DDD opcional; a coluna também pode ser omitida |
| Rua | `address.street` | Texto |
| Número | `address.number` | Inteiro não negativo |
| Bairro | `address.neighborhood` | Texto |
| Gênero | `gender` | Descrição, nome ou código de `Gender` |
| Escolaridade | `education` | Descrição, nome ou código de `Education` |
| Situação de trabalho | `workState` | Descrição, nome ou código de `WorkState` |
| Deficiência | `disabilities` | Uma ou mais descrições, nomes ou códigos de `Disabilities`, separados por vírgula, ponto e vírgula ou quebra de linha |
| ID do curso | `courseOfInterestId` | Inteiro positivo correspondente ao `id` de um curso cadastrado |
| Data de cadastro | `registerDate` | `dd/MM/aaaa`, `dd/MM/aaaa HH:mm:ss`, `aaaa-MM-dd` ou data/hora ISO local |

Como regra inicial, todos os campos acima são obrigatórios, exceto nome social e contato de familiar. Cabeçalhos e descrições dos enums ignoram maiúsculas, acentos, espaços e pontuação. Também são aceitos os nomes Java dos campos e aliases como `Carimbo de data/hora`, `Endereço de e-mail` e `Logradouro`. Para títulos diferentes do formulário, acrescente aliases em `RegisterSheetMapper.Column`.

Na coluna `ID do curso`, informe, por exemplo, `42` se esse for o ID do curso desejado no banco. Também são aceitos `courseId` e `courseOfInterestId`. Quando existe uma coluna explícita de ID, ela prevalece sobre `Curso de interesse`/`courseOfInterest`, que pode conter o nome escolhido no formulário. Sem a coluna explícita, esses dois cabeçalhos antigos continuam aceitos, mas seu conteúdo deve ser o ID, não o nome. Um ID explícito vazio ou inválido não usa o valor da coluna de nome como alternativa. Não são aceitos zero, negativos, casas decimais, notação científica ou nomes no campo de ID. `collect()` e o Quickstart validam apenas o formato e retornam uma referência `Course` contendo o ID; a existência do curso é verificada por `importRegisters()` ao acessar o banco.

Para o layout com nome do curso em **Q** e ID calculado em **S**, use o cabeçalho `Curso de interesse` em Q1 e `ID do curso` em S1. O intervalo de leitura deve incluir a coluna S. Com o catálogo na aba `Cursos` (A = nome, B = ID), a fórmula de S2 é:

```excel
=SE(Q2=""; ""; PROCV(Q2; Cursos!A:B; 2; FALSO))
```

Aplique a fórmula às linhas de inscrição necessárias. O backend lê o resultado calculado, não a expressão da fórmula. Um nome sem correspondência gera erro de ID na importação, em vez de selecionar outro curso silenciosamente.

O formulário também pode usar `Endereço (rua)`, `Trabalha atualmente?` e `Data da inscrição`. Quando a data de inscrição e o carimbo de data/hora existem juntos, a data de inscrição prevalece. O carimbo só é usado quando não existe uma coluna específica de data de inscrição/cadastro.

Os telefones são armazenados como texto com DDD, apenas com os 10 ou 11 dígitos nacionais. A coleta aceita máscaras como `(11) 99999-0000` e o prefixo explícito `+55`. A validação confere o formato, sem verificar se o número existe. O telefone pessoal é obrigatório mesmo quando a resposta sobre WhatsApp é `Não`; essa resposta é armazenada separadamente como `false`. O telefone de familiar vazio fica `null` e não recebe a indicação de WhatsApp do telefone pessoal. Na planilha, adicione as novas colunas usando os títulos acima; também é aceito `Telefone pessoal` no lugar de `Contato com WhatsApp`.

Exemplos de enums: `Feminino`, `FEMALE` ou `1`; `Ensino Médio Completo`, `HIGH_SCHOOL_COMPLETE` ou `5`; `Não, somente estudo` ou `7`; `Nenhuma` ou `6`. A lista completa está em `src/main/java/com/enums`.

As deficiências são um `Set<Disabilities>`, sem duplicatas. Exemplos de célula: `Auditiva, Visual`, `Intelectual; Física/Motora` ou `1, 4`. `Nenhuma` e `Sem Declaração` devem aparecer isoladamente. A opção `Múltiplas` foi removida: informe as deficiências específicas. Um item desconhecido invalida a linha inteira, sem descartar silenciosamente parte da resposta.

As deficiências pertencem à pessoa. O mapeamento JPA usa `person_disabilities`, com `person_id` e `disability`, guardando o nome de cada enum. A combinação das duas colunas é única e a V1 já cria essa estrutura. O uso de `@ElementCollection` com `@Enumerated(EnumType.STRING)` segue a [documentação de Jakarta Persistence](https://jakarta.ee/specifications/platform/9.1/apidocs/jakarta/persistence/enumerated.html).

Formate a coluna CPF como texto no Sheets para preservar zeros à esquerda. A coleta valida o formato e remove a máscara; não verifica os dígitos verificadores. O número do endereço deve ser um inteiro não negativo de até 2147483647; `s/n` e `12A` geram erro. A data/hora é convertida para `LocalDate`, descartando o horário.

## Catálogo automático de cursos

O catálogo usa `app.sheets.spreadsheet-id` e a aba existente **Cursos**. O backend publica **A = nome** e **B = ID**, com os cabeçalhos `Nome do curso` e `ID do curso`. IDs são gravados como texto para preservar todos os dígitos. O nome da aba é validado e deve ser `Cursos`.

```properties
app.sheets.catalog-enabled=false
app.sheets.catalog-sheet-name=Cursos
app.sheets.catalog-interval-ms=300000
app.sheets.catalog-initial-delay-ms=10000
app.sheets.catalog-dispatch-interval-ms=1000
app.sheets.connect-timeout-ms=10000
app.sheets.read-timeout-ms=30000
```

- A sincronização fica desabilitada por padrão e é independente de `check-enabled`. Cadastre, edite ou exclua um curso pela API: depois do commit, o evento apenas marca trabalho pendente. A tarefa agendada publica um snapshot atualizado, sem fazer chamadas ao Google dentro da transação ou da requisição HTTP.
- O agendamento agrupa mudanças e faz reconciliação completa na inicialização e a cada intervalo. Falhas preservam o cadastro no banco e são novamente tentadas na reconciliação periódica. As execuções são serializadas dentro de uma instância; mantenha uma única instância publicadora para esse catálogo.
- Somente valores de **Cursos!A:B** são substituídos, em uma única requisição atômica, seguida de leitura de conferência. Colunas C em diante, formatação e outras abas não são alteradas. Linhas obsoletas de A:B são limpas; **um banco sem cursos deixa somente o cabeçalho no catálogo**. Confira/guarde o catálogo manual antes de habilitar.
- A aba não é criada ou redimensionada automaticamente. Ela deve existir e ter espaço para o cabeçalho e os cursos. A aba de importação deve ser explicitamente informada no intervalo e não pode ser `Cursos`.
- Nomes repetidos após normalização de caixa/espaços, ou contendo `*`, `?` ou `~`, impedem a publicação completa para não tornar a busca por nome ambígua. O backend não renomeia cursos nem acrescenta restrição de unicidade ao banco. Corrija a ambiguidade no cadastro antes de sincronizar.
- A publicação mantém nomes como texto literal, não como fórmulas. O backend não instala fórmulas ou modifica a coluna S da aba principal; configure o cabeçalho e a fórmula descritos na seção anterior.

### Autorizar e ativar

1. Confira o catálogo com a coleta desativada enquanto ajusta as fórmulas. Em um banco novo, use `app.sheets.check-enabled=false`. Se já houver configuração salva, desative a coleta pela API.
2. Configure `app.sheets.catalog-enabled=true` no arquivo local, **sem iniciar a aplicação ainda**.
3. Execute `com.SheetsQuickstart` pela IDE com o argumento **`--authorize`** e aceite a permissão de escrita com uma conta que possa editar o arquivo. Esse modo somente autoriza: não lê inscrições, não acessa o banco e não publica o catálogo.
4. A autorização de escrita é armazenada na chave `catalog-user`, separada da chave `user` usada pela leitura. Os tokens existentes não são apagados. Sem autorização válida, os serviços de fundo falham de forma controlada e não abrem navegador nem esperam consentimento.
5. Inicie o backend e confira **Cursos!A:B** após a sincronização. Mantenha `ID do curso` em S1, a fórmula em S2 e o intervalo de leitura incluindo S. Depois da conferência, habilite a importação quando desejar.

Para desabilitar a publicação, use `app.sheets.catalog-enabled=false` e reinicie. A importação volta a usar a autorização de leitura da chave `user`; dados já publicados no catálogo não são apagados ao desabilitar. Não execute autorização automática no agendamento nem remova `StoredCredential` para trocar permissões.

## Configuração local e Git

O ID da planilha, o nome da aba e os dados de acesso ao banco ficam em `src/main/resources/application.properties`, ignorado pelo Git. As credenciais OAuth (`src/main/resources/credentials.json`) e a pasta `tokens/` também estão ignoradas.

Para preparar uma nova cópia do projeto, copie o modelo sem dados privados:

```powershell
Copy-Item application.properties.example src/main/resources/application.properties
```

Preencha o arquivo local com `app.sheets.spreadsheet-id`, `app.sheets.range` e os dados do banco. O modelo também aceita `GOOGLE_SHEETS_SPREADSHEET_ID`, `GOOGLE_SHEETS_RANGE`, `DB_URL`, `DB_USERNAME` e `DB_PASSWORD`. O ID e o intervalo ficam vazios quando não configurados. Preserve seu arquivo local existente; a cópia do modelo é necessária apenas na configuração inicial.

Em valores do arquivo `.properties`, represente acentos com escapes Unicode, como `\u00e7` para `ç`, ou use a variável de ambiente para o intervalo. Isso preserva os nomes das abas no carregamento da configuração.

## Executar pela IDE

1. Use Java 25 e habilite o processamento de anotações do Lombok.
2. Mantenha as credenciais OAuth de aplicativo desktop em `src/main/resources/credentials.json`, com a API do Google Sheets habilitada no projeto Google.
3. Configure o ID, o intervalo e a linha do cabeçalho no `application.properties` local. Execute o `main` de `com.SheetsQuickstart` sem argumentos para usar esses valores. Se houver argumentos antigos na configuração de execução do IntelliJ, remova-os. Para substituir os valores apenas nessa execução, use:

   ```text
   ID_DA_PLANILHA "'Nome da aba'!A1:Z"
   ```

   Use o ID presente entre `/d/` e `/edit` na URL da planilha. O intervalo deve começar na linha do cabeçalho. Para um cabeçalho na linha 5, use `"'Minha aba'!A5:Z" 5` após o ID.

   O intervalo usa o nome exato da aba, não o nome do arquivo. Se o Google retornar `Unable to parse range`, confira esse nome e o intervalo informado.

4. Para a primeira autorização ou renovação, execute `com.SheetsQuickstart` com o argumento `--authorize` e use uma conta que tenha acesso à planilha. O retorno OAuth usa a porta local 8888. Depois, remova esse argumento para executar a coleta. A coleta e os serviços de fundo reutilizam a autorização salva sem abrir navegador. Para publicar o catálogo, siga a seção Catálogo automático de cursos e autorize com `catalog-enabled=true`.

O console mostra somente a quantidade de cadastros e os erros, sem imprimir dados pessoais. Para acessar os objetos, use `result.registers()` no serviço. O Quickstart carrega `application.properties` e resolve suas variáveis de ambiente sem iniciar o banco ou o agendamento, usando o [carregador de configuração do Spring Boot](https://docs.spring.io/spring-boot/api/java/org/springframework/boot/context/config/ConfigDataEnvironmentPostProcessor.html). Os argumentos opcionais acima prevalecem sobre a configuração local.

## Usar no Spring

O Spring carrega o `application.properties` local e preenche `SheetsProperties`. Injete `RegisterCollectionService` em outro componente e chame `collect()`:

```java
SheetImportResult result = registerCollectionService.collect();
List<Register> registers = result.registers();
```

Configurações disponíveis no `application.properties` local: `app.sheets.spreadsheet-id`, `app.sheets.range`, `app.sheets.header-row`, `app.sheets.credentials-path`, `app.sheets.tokens-directory` e `app.sheets.oauth-port`. Para credenciais fora do projeto, use `app.sheets.credentials-path=file:C:/caminho/credentials.json`. Para usar uma variável de ambiente personalizada, configure explicitamente o vínculo, por exemplo `app.sheets.spreadsheet-id=${GOOGLE_SHEETS_SPREADSHEET_ID}`. Ajuste `header-row` para o número real da primeira linha do intervalo, usado no relatório de erros.

A autenticação de fundo usa apenas a autorização salva, validando sua permissão ao criar o cliente; nunca solicita consentimento interativo. Use `SheetsQuickstart --authorize` explicitamente se a autorização estiver ausente, expirada/revogada ou sem a permissão necessária. A aplicação Spring continua usando a configuração PostgreSQL existente. Erros de rede/autorização e cabeçalhos inválidos interrompem a coleta; erros de conteúdo descartam apenas a linha afetada e são retornados no relatório. Confira `errors()` antes de consumir os registros.

## Checagem automática

Execute `com.QualificaMaisAnaliticApplication` no IntelliJ ou `.\mvnw.cmd spring-boot:run` e mantenha a aplicação aberta. O `SheetsQuickstart` continua executando apenas uma coleta manual.

Em `src/main/resources/application.properties`, configure:

```properties
app.sheets.check-enabled=true
app.sheets.check-interval=5m
app.sheets.check-initial-delay=10s
```

O padrão faz a primeira checagem após 10 segundos e espera 5 minutos após o fim de cada execução para começar a próxima. São aceitos intervalos como `30s`, `5m` ou `1h`; use um intervalo maior que zero. O atraso inicial pode ser `0s`. O agendamento usa [fixed delay do Spring](https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/scheduling/annotation/Scheduled.html), evitando sobreposição das execuções dessa tarefa na mesma instância.

O arquivo oferece as variáveis `GOOGLE_SHEETS_CHECK_ENABLED`, `GOOGLE_SHEETS_CHECK_INTERVAL` e `GOOGLE_SHEETS_CHECK_INITIAL_DELAY` como alternativa à edição. `app.sheets.check-enabled` e `app.sheets.spreadsheet-id` fornecem os valores iniciais até o primeiro salvamento pela API. O intervalo entre ciclos, o intervalo de células e as credenciais são configurados no servidor.

Cada ciclo relê todo o intervalo, localiza ou cria as pessoas por CPF e processa as inscrições por curso, registrando as quantidades, divergências e erros por linha. Falhas de leitura ou persistência são registradas, e o próximo ciclo tenta novamente. A aplicação usa o PostgreSQL configurado durante a inicialização; a autorização Google ocorre na primeira coleta, reutilizando os tokens existentes. Para a primeira autorização, execute o Quickstart e conclua o fluxo no navegador antes de deixar a rotina rodando sem interação.

### Configurações da coleta na API

As duas rotas exigem `Authorization: Bearer <token>` de um usuário `ADMIN`.

| Método e rota | Resultado |
| --- | --- |
| `GET /api/sheets/settings` | `200` com a configuração atual. |
| `PUT /api/sheets/settings` | Recebe os dois campos em JSON e devolve `200` com a configuração salva. |

```json
{
  "enabled": true,
  "spreadsheetId": "1AbC_def-123"
}
```

Envie o ID que aparece entre `/d/` e a próxima `/` no link do Google Sheets. Ao desligar, envie `enabled: false` com o ID atual para mantê-lo preenchido ou com `spreadsheetId: ""` para limpá-lo. Campos ausentes, IDs fora do formato aceito e a ativação com ID vazio retornam `400`.

O próximo ciclo lê os valores salvos no banco. Uma importação já iniciada pode terminar com a configuração anterior. A conta Google autorizada no servidor precisa ter acesso à planilha escolhida.

## Implantação no Ubuntu: Podman, Nginx e HTTPS

### Estado registrado em 07/10/2026

Esta seção registra a operação confirmada nesta sessão; não representa uma nova inspeção remota feita durante a atualização dos documentos. As saídas do Ubuntu e os resultados de login foram fornecidos pelo usuário. O agente também conferiu, no Windows, a CA instalada, seu fingerprint e uma requisição HTTPS com validação normal, retornando 200; o OpenAPI anunciou `https://192.168.1.83`.

```text
Navegador / futuro JavaFX
        HTTPS 192.168.1.83:443
                   |
              Nginx no host
                   |
           HTTP 127.0.0.1:8080
                   |
         API no container Podman
                   |
          PostgreSQL db:5432
```

- Projeto no servidor: `/home/qualificaProject/qualificaMaisAnalitic`.
- Comando usado: `sudo docker compose`; a saída informa emulação por Podman e uso do provedor externo `/usr/libexec/docker/cli-plugins/docker-compose`.
- Containers: `qualifica-db-1` e `qualifica-api-1`, na rede `qualifica_default`; imagem da API `qualifica-api:0.1.0`.
- Versões informadas pelo servidor: Nginx 1.28.3 (Ubuntu), OpenSSL 3.5.5 e PostgreSQL 18.6.
- API publicada somente no loopback do host: `127.0.0.1:8080:8080`; não abrir a porta 8080 para os agentes.
- Nginx já atendia na porta 80 pelo site padrão, que foi preservado. HTTPS foi acrescentado em um site separado.
- UFW estava `inactive` na consulta fornecida; não foi ativado nesta etapa. Isso não constitui uma auditoria das demais regras de rede.
- No servidor: bootstrap retirado após o cadastro inicial; coleta e catálogo Google mantidos desligados. A validação real do catálogo no desenvolvimento local em 06/10 não significa ativação no Ubuntu.

**Arquivos locais reconciliados:** Dockerfile agora contém build Maven em JDK 25, estágio JRE 25, usuário não root e entrada `java -jar /app/app.jar`. Compose atual usa `always` nos dois serviços e as duas variáveis de proxy abaixo, mantendo banco sem porta publicada, volume PostgreSQL existente, Google desligado e bootstrap opcional vazio. Os três arquivos Dockerfile, compose.yaml e .dockerignore foram transferidos e seus hashes conferidos pelo usuário. Isso não é auditoria de toda a configuração remota. A imagem alternativa foi testada no Ubuntu; a build multi-stage Maven/JRE permanece pendente, conforme registrado abaixo.

### Validação local dos arquivos de implantação — 07/10/2026

Validação local em **07/10/2026**: quatro testes de contrato do Compose aprovados; JAR empacotado em cópia sem configurações privadas/OAuth e iniciado com PostgreSQL temporário exclusivo. Flyway V1–V5 aplicado; OpenAPI 200, acesso anônimo à rota protegida 401, senha inválida 401 e login 200 antes/depois de retirar o bootstrap temporário. Cabeçalhos encaminhados fizeram o OpenAPI anunciar `https://192.168.1.83`. API e cluster temporários encerrados e fontes/migrações preservadas. Nenhum acesso ao banco de trabalho, Google ou Ubuntu; nenhum deploy, commit ou push.

**Limites:** não foi construída/executada a imagem Linux neste Windows; Docker/Podman indisponíveis. O JAR foi empacotado com `-DskipTests`; a suíte JUnit completa não foi reexecutada. O teste de cabeçalhos usou HTTP local, não uma nova conexão TLS nem o Nginx real. Esses limites descrevem a etapa local anterior à implantação: posteriormente, a imagem alternativa JDK/JAR foi construída e testada no Ubuntu. A build multi-stage Maven/JRE e HTTPS/login após reboot com a nova imagem continuam pendentes.

Evidências locais (ignoradas pelo Git): `target/deployment-local-validation-summary.json`, `target/deployment-contract-validation.log` e `target/deployment-package-validation.log`. Logs detalhados e cópia isolada da rodada final: `C:/Users/USER/AppData/Local/hermes/cache/scratch/qualifica-deploy-20261007-7e483cef/verified-rerun/`.

### Imagem alternativa e atualização da API — 07/10/2026

Resultados registrados a partir dos logs e confirmações enviados pelo usuário; nenhuma nova conexão SSH ou reexecução foi realizada durante esta correção documental.

- **Build original bloqueada:** Maven falhou por `Temporary failure in name resolution` ao resolver o parent POM e por `Read timed out` ao baixar `simpleclient_bom:0.16.0`. O diagnóstico mostrou espera por resposta HTTPS durante resolução de dependências. A causa definitiva da instabilidade não foi estabelecida; não alterar versões nem desabilitar TLS para ocultar essas falhas.
- **Alternativa construída:** JAR da cópia limpa validada no Windows, sem configurações privadas/OAuth, com fontes Java/SQL reconferidas. O usuário construiu `localhost/qualifica-api:offline` no Ubuntu usando `--pull=never --network=none` e a base JDK 25 já disponível. Imagem ID `933dd0a1024c5a11de1be3643a81b0edeaf205eea3ed30c4d4585aeab0d7432f`, executando como usuário não root. Essa imagem contém **JDK**, não a JRE final do Dockerfile multi-stage; não comprova build Maven no Ubuntu.
- **Teste isolado:** PostgreSQL/API temporários, sem acesso ao banco principal. Após corrigir as variáveis de datasource ausentes, Flyway aplicou V1–V5 e a API iniciou. OpenAPI retornou **200** e rota protegida sem token **401** dentro do container. A porta 18080 inicialmente expirava na rede de teste `--internal`; após usar uma bridge dedicada comum, o host também retornou **200/401**. Login nesse banco Linux de teste não foi realizado, pois bootstrap estava vazio.
- **Atualização principal:** procedimento de retag da imagem alternativa para `docker.io/library/qualifica-api:0.1.0` e recriação somente da API, sem build, pull ou dependências. O usuário confirmou **HTTPS HTTP 200** e **login realizado**. A última listagem mostrou API criada/rodando há 5 minutos em `127.0.0.1:8080`, enquanto o banco estava criado há 24 horas/rodando há 6 horas, compatível com banco não recriado nesta troca. O ID exato da imagem do container principal não foi reinspecionado; a listagem mostra seu nome/tag.
- **Backup e rollback:** backup de arquivos confirmado em `/root/qualifica-deploy-backup/pre-update.D4aCjS`; tag de rollback orientado `localhost/qualifica-api:pre-update-D4aCjS`, não reinspecionado na saída final. Preservar backup, rollback e contexto offline até estabelecer um build reproduzível. Backup de arquivos **não comprova dump/restauração PostgreSQL**; scratch local não é armazenamento permanente.
- **Limpeza ainda não comprovada integralmente:** remoção dos containers/redes e dos env-files temporários foi orientada. A saída final de Compose lista somente o projeto principal, não prova ausência global desses recursos ou de eventuais volumes anônimos de teste. Identificar os recursos antes de removê-los; não usar `prune`, `down -v` ou remoção de volumes principais para concluir a limpeza.

O procedimento de promoção usado foi:

```bash
# Histórico da troca; não executar novamente como teste de build.
sudo podman tag localhost/qualifica-api:offline docker.io/library/qualifica-api:0.1.0
sudo docker compose up -d --no-build --pull never --no-deps --force-recreate api
```

A troca exige confirmar previamente que o banco existente está em execução; `--no-deps` não inicia um banco parado. Não usar construção automática com o Dockerfile original para substituir a API funcional enquanto os downloads continuam instáveis. Bootstrap e Google permanecem desligados no servidor.

### Bootstrap, API e reinício dos containers

Após confirmar o primeiro login, o usuário deixou `BOOTSTRAP_USERNAME=` e `BOOTSTRAP_PASSWORD=` vazios no `.env` do servidor; `DB_PASSWORD` foi preservada. A recriação da API não apagou o usuário existente; login continuou retornando 200. Não há reset de usuários nem autorização para limpar o banco.

Configuração **aplicada no servidor**, como trecho de referência, não arquivo completo:

```yaml
services:
  db:
    restart: always
  api:
    restart: always
    environment:
      SERVER_FORWARD_HEADERS_STRATEGY: framework
      SERVER_TOMCAT_REDIRECT_CONTEXT_ROOT: "false"
      APP_SHEETS_CHECK_ENABLED: "false"
      APP_SHEETS_CATALOG_ENABLED: "false"
    ports:
      - "127.0.0.1:8080:8080"
```

O Spring usa o tratamento de cabeçalhos do framework para reconhecer o protocolo original; o ajuste do Tomcat evita redirecionamento do contexto antes de considerar HTTPS no proxy.[2]

A unidade `podman-restart.service` **instalada neste servidor** contém `start --all --filter restart-policy=always` e `stop --all --filter restart-policy=always`. Por isso os containers foram alinhados com `always`, e o serviço habilitado. Não generalizar essa unidade a todas as versões do Podman; a documentação permite filtrar containers por política de reinício.[3]

- A unidade é geral para os containers rootful selecionados, não exclusiva do Qualifica.
- `always` pode iniciar no boot containers parados manualmente antes dele; considerar isso ao planejar manutenção.
- Reboot anterior à troca da imagem: PostgreSQL voltou `Up ... (healthy)`, API voltou `Up` e OpenAPI retornou 200 **sem start/restart manual**. Isso não valida automaticamente o boot da imagem alternativa atual.
- Nginx retornou `enabled`; **HTTPS e login após novo reboot com a imagem atual ainda não foram testados**.

Para conferir, sem mudar dados:

```bash
sudo systemctl is-enabled podman-restart.service
sudo systemctl is-enabled nginx
sudo podman inspect qualifica-db-1 qualifica-api-1 \
  --format '{{.Name}}: {{.HostConfig.RestartPolicy.Name}}'
sudo podman ps -a --format 'table {{.Names}}\t{{.Status}}'
```

`Up` sozinho não prova que a API terminou de inicializar; conferir o log e a resposta HTTP.

### Nginx e cabeçalhos encaminhados

Arquivo usado: `/etc/nginx/sites-available/qualifica-https`, com link em `/etc/nginx/sites-enabled/qualifica-https`. O site `default` foi preservado. Configuração aplicada e validada:

```nginx
server {
    listen 443 ssl default_server;
    server_name 192.168.1.83;

    ssl_certificate /etc/nginx/qualifica-tls/server.crt;
    ssl_certificate_key /etc/nginx/qualifica-tls/server.key;
    ssl_protocols TLSv1.2 TLSv1.3;

    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header Forwarded "";
        proxy_set_header X-Forwarded-For $remote_addr;
        proxy_set_header X-Forwarded-Host $host;
        proxy_set_header X-Forwarded-Port 443;
        proxy_set_header X-Forwarded-Proto https;
        proxy_set_header X-Forwarded-Prefix "";
    }
}
```

TLS termina no Nginx. Manter a chave privada restrita e legível pelo processo mestre; somente o certificado público é enviado aos clientes.[1] O bloco acima define os cabeçalhos encaminhados no proxy; não remover essa fronteira ao usar `framework` no Spring.

Antes de aplicar alterações no site:

```bash
sudo nginx -t
# Somente após sucesso:
sudo systemctl reload nginx
```

`nginx -t` passou, a recarga foi executada e a chamada HTTPS chegou à API. Nenhum redirecionamento HTTP→HTTPS foi acrescentado ao site padrão nesta etapa; agentes devem usar explicitamente a URL HTTPS.

### Certificados e renovação

CA interna: **Qualifica Internal Root CA**. O certificado do servidor foi emitido com essa CA usando OpenSSL `req -x509 -CA ... -CAkey ...`.[5]

| Item | Registro desta emissão |
| --- | --- |
| CA pública | `/root/qualifica-ca/ca.crt` |
| Chave privada da CA | `/root/qualifica-ca/ca.key`, protegida por senha |
| Certificado do servidor | `/etc/nginx/qualifica-tls/server.crt` |
| Chave privada do servidor | `/etc/nginx/qualifica-tls/server.key`, sem senha para o Nginx, com acesso restrito |
| Emissor do servidor | `CN=Qualifica Internal Root CA` |
| SAN do servidor | `IP Address:192.168.1.83` |
| Validade do servidor | 07/10/2026 13:20:49 UTC até **07/10/2027 13:20:49 UTC** |
| Validade da CA | 07/10/2026 13:14:14 UTC até 04/10/2036 13:14:14 UTC |

Fingerprint SHA-256 da CA pública, conferido no Windows e no arquivo DER baixado:

```text
43:DD:69:5E:BD:C6:C5:94:8C:90:CB:F3:FA:09:22:85:8A:E2:44:F2:99:16:F5:CC:27:5B:E9:12:08:0A:2E:1D
```

Validação executada no Ubuntu, com resultado `server.crt: OK`:

```bash
sudo openssl verify \
  -CAfile /root/qualifica-ca/ca.crt \
  -purpose sslserver \
  -verify_ip 192.168.1.83 \
  /etc/nginx/qualifica-tls/server.crt
```

HTTPS executado no servidor antes e depois do ajuste do Spring, ambos com 200:

```bash
sudo curl --cacert /root/qualifica-ca/ca.crt \
  --connect-timeout 5 --max-time 15 \
  -sS -o /dev/null -w 'HTTP %{http_code}\n' \
  https://192.168.1.83/v3/api-docs
```

Não usar `-k`, exceção de navegador ou desativação de validação TLS como prova de segurança. Exportar/distribuir apenas a CA pública; nunca `ca.key` ou `server.key`. Guardar senha e backup protegido da chave da CA, preferencialmente offline. Backup da CA e renovação **ainda não foram comprovados**. Planejar aviso e renovação antes de 07/10/2027; validar o novo certificado e testar/recarregar Nginx antes de considerar a renovação concluída. Troca de IP exige nova validação do SAN e dos clientes.

### Confiança no Windows, Firefox e futuro JavaFX

Exportação pública usada no servidor:

```bash
sudo openssl x509 -in /root/qualifica-ca/ca.crt \
  -outform DER -out "$HOME/qualifica-ca.cer" &&
sudo chmod 0644 "$HOME/qualifica-ca.cer"
```

Download usado no PowerShell do Windows:

```powershell
scp qualifica@192.168.1.83:qualifica-ca.cer "$env:USERPROFILE\Downloads\qualifica-ca.cer"
```

- **Windows:** certificado importado em `Cert:\CurrentUser\Root`, não em todos os usuários. O agente confirmou subject/fingerprint no repositório e no arquivo DER; `Invoke-WebRequest` sem contorno TLS retornou 200 e OpenAPI anunciou a URL HTTPS.
- **Firefox deste usuário:** inicialmente havia uma exceção, que foi removida. A tela sem exceção mostrou `SEC_ERROR_UNKNOWN_ISSUER`. Foi importado `qualifica-ca.cer` em Configurações → Privacidade e segurança → Certificados → Ver certificados → Autoridades → Importar. Marcada somente a confiança para identificar **sites**, sem confiança para email. Usuário confirmou abertura sem avisos e login 200 em HTTPS. Estes passos registram a interface utilizada, não garantem os mesmos rótulos em todas as versões.
- **Demais PCs/perfis:** ainda não validados; não presumir que a importação feita nesta conta se aplica a todos.
- **JavaFX:** projeto ainda não existe. Confiança na CA, validação do IP e integração com login/refresh serão configuradas/testadas quando o cliente for criado; não desabilitar verificações TLS como alternativa.

URL validada pelo navegador: `https://192.168.1.83/swagger-ui/index.html`. O sucesso com uma exceção não foi aceito como encerramento: ela foi removida, a confiança corrigida e o login repetido sem avisos.

### Falhas resolvidas e próximos cuidados

- `UnknownHostException: db`: banco estava `Exited (0)` enquanto a API reiniciava. `--no-deps` recriou só a API e não ligou o banco parado. Ambos constavam na mesma rede. Iniciar o banco, confirmar `accepting connections` e reiniciar a API restabeleceu 200; não foi necessário mudar senha, Flyway, IP do banco ou volume. A origem do desligamento anterior não foi estabelecida.
- Reinício: serviço estava `disabled`/`inactive`; após habilitar, a unidade foi conferida e as políticas efetivas atualizadas para `always`. Reboot validou banco/API; não atribuir automaticamente o desligamento anterior a essa configuração sem evidência adicional.
- SSH: o PC associava o IP ao MAC diferente do fotografado no servidor. Um mapeamento direcionado ao MAC confirmado restabeleceu SSH e foi tornado persistente pelo usuário. É um contorno daquele PC, **não uma resolução definitiva de possível conflito IP/rede**; acesso de outros agentes ainda precisa de teste. Não apagar `known_hosts` ou aceitar mudança de chave sem conferir identidade.
- Firefox: a correção foi confiar na CA pública verificada, não prosseguir pela tela de risco.

Pendências operacionais: resolver DNS/timeouts e validar a build multi-stage Maven/JRE reproduzível; conferir a limpeza integral dos recursos de teste e preservar contexto offline/rollback; validar HTTPS/login após reboot com a nova imagem e em outros PCs; criar/confirmar backup protegido da CA e rotina de renovação; automatizar backup do PostgreSQL e provar restauração em ambiente separado; tratar a dependência do contorno de rede; validar monitoramento e decidir ativação de Sheets **no servidor** com autorização e backup próprios. Não declarar teste de carga, hardening completo, restauração, auditoria de firewall ou confiança JavaFX como concluídos.

## Testes

```powershell
.\mvnw.cmd test
```

O perfil `test` usa dados fictícios, H2 em memória por padrão, Flyway e validação de schema; coleta Google e bootstrap desabilitados. A configuração `test.db.*` permite executar as integrações em PostgreSQL isolado. Não execute a suíte contra o banco de trabalho: os testes limpam suas tabelas.

Resultado em 06/10/2026: **484 testes aprovados em H2 e 484 em PostgreSQL 18.6 isolado**, zero falhas, erros ou ignorados, incluindo os 17 casos de aulas em lote. Confirmados cadastro, validações, rollback por datas repetidas/aula existente e conflito de horário de inscrito, além da consulta de inscrição sem corpo e contrato Swagger. Java/SQL da cópia conferidos com o workspace por SHA-256, sem diferenças. Configuração privada excluída; nenhuma chamada Google real ou acesso ao banco de trabalho. Cluster PostgreSQL temporário dedicado, restrito a loopback, encerrado e status sem servidor confirmado.

Evidências: `target/courseclass-batch-final-summary.json` (H2), `target/courseclass-batch-postgres-summary.json` e `target/courseclass-batch-full-postgres.log`. Os resumos registram as cópias de validação e contagens. Resultados anteriores de 427 e 457 são históricos.

| Área | Cobertura |
| --- | --- |
| Autenticação | 29 casos HTTP com Bearer real, relógio controlado, expiração/renovação/logout, perfis com acesso igual, rotação simultânea, token expirado em rotas públicas e limite de senha em bytes; 3 casos de cadastro inicial e 2 da migração V4. |
| API e serviços | `ApiControllerTests` e `ApiExceptionHandlerTests`: sucesso, erros 400/404/405/409/415/500, dados obrigatórios, limites de texto, datas, e-mail, PATCH parcial de endereço, histórico, rollback e Swagger da consulta de inscrição sem corpo. |
| Aulas em lote | `CourseClassBatchTests`: 17 casos, cadastro persistido, validações, datas repetidas, duplicidade tardia, conflito de inscrito e rollback integral sem mensagem de sucesso parcial; endpoint documentado no Swagger. |
| Importação | Reimportação, divergências, dados preservados, horários por ID de curso, conflitos existentes/entre linhas e rollback do lote, endereço e deficiências. |
| Regras de aula | `ClassScheduleLifecycleTests`: 15 casos de criação após inscrição, reagendamento, validação de horários, cancelamento/adiamento, reativação e proteção de presenças. |
| Concorrência | Unicidade de pessoa/curso, pessoa/aula e curso/dia; 11 casos de inscrição API/Sheets e 12 casos de lotes em ordem inversa/mudanças de aula e seis novos casos de cancelamento × presença, reativação × inscrição e reativação × mudança de aula, nas duas ordens. |
| Migrações | V1 inicial, V2 campos obrigatórios, cinco casos da V3, dois da V4 e três da V5; conversão, padrões, IDs/dados/presenças preservados, reexecução e restrições SQL. |
| Validação | CPF conforme limpeza definida, telefones, deficiências, campos omitidos, mapper, coleta/scheduler simulados e contexto Spring. |

As verificações de concorrência usam transações independentes e conferem o estado confirmado. A suíte não equivale a teste de carga ou validação operacional do servidor. CPF é normalizado por quantidade de dígitos, sem cálculo de dígitos verificadores.

Para apenas API, autenticação ou os fluxos de aula:

```powershell
.\mvnw.cmd test "-Dtest=ApiControllerTests"
.\mvnw.cmd test "-Dtest=AuthControllerTests,InitialUserConfigurationTests,AuthMigrationTests"
.\mvnw.cmd test "-Dtest=ClassScheduleLifecycleTests,ConcurrentClassAndBatchTests,ClassTimeStatusMigrationTests"
.\mvnw.cmd test "-Dtest=CourseClassBatchTests"
```

Também é possível usar PostgreSQL exclusivo para testes, criado previamente e inicialmente vazio:

```powershell
.\mvnw.cmd test "-Dtest.db.url=jdbc:postgresql://127.0.0.1:55453/validation_tests" "-Dtest.db.driver=org.postgresql.Driver" "-Dtest.db.username=validation_test"
```

A porta e o banco são exemplos; o servidor usado na validação foi encerrado. Senha opcional por `TEST_DB_PASSWORD`. Os testes removem registros e criam schemas temporários: nunca apontar para banco de trabalho.

## Sources

[1] https://nginx.org/en/docs/http/configuring_https_servers.html — Nginx: HTTPS
[2] https://docs.spring.io/spring-boot/how-to/webserver.html — Spring Boot: proxy e forwarded headers
[3] https://docs.podman.io/en/latest/markdown/podman-start.1.html — Podman: start e filtro de reinício
[5] https://docs.openssl.org/3.5/man1/openssl-req — OpenSSL: emissão de certificados

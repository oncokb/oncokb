# OncoKB Core

Repository for OncoKB, a precision oncology knowledge base.

The core of OncoKB Annotation service.

## Status

[![Application CI](https://github.com/oncokb/oncokb/workflows/Application%20CI/badge.svg)](https://github.com/oncokb/oncokb/actions?query=workflow%3A%22Application+CI%22) [![Unit Tests](https://github.com/zhx828/oncokb/workflows/Unit%20Tests/badge.svg)](https://github.com/oncokb/oncokb/actions?query=workflow%3A%22Unit+Tests%22) [![Release Management](https://github.com/oncokb/oncokb/workflows/Release%20Management/badge.svg)](https://github.com/oncokb/oncokb/actions?query=workflow%3A"Release+Management") [![Sentrey Release](https://github.com/oncokb/oncokb/workflows/Sentrey%20Release/badge.svg)](https://github.com/oncokb/oncokb/actions?query=workflow%3A%22Sentrey+Release%22)

## Info

<a href="https://ascopubs.org/doi/full/10.1200/PO.17.00011"><img src="https://img.shields.io/badge/DOI-10.1200%2FPO.17.00011-1c75cd" /></a>

## Running Environment

Please confirm your running environment is:

- **Java version: 8**
- **MySQL version: 8.0.36**

### MySQL Setup

Run:

```sql
ALTER USER 'root'@'localhost' IDENTIFIED WITH mysql_native_password BY 'your_password';
FLUSH PRIVILEGES;
```

Replace `your_password` with your MySQL password. Otherwise, you may see MySQL authentication or `NullPointerException` errors during `mvn test`.

## Prepare properties files

```
cp -r core/src/main/resources/properties-EXAMPLE core/src/main/resources/properties
# Otherwise you will not see logs
# You can also do -Dlog4j.configuration=file:core/src/main/resources/properties/log4j.properties
# if you want to skip this step
cp core/src/main/resources/properties-EXAMPLE/log4j.properties core/src/main/resources/log4j.properties
```

### Properties file

1. database.properties
    - jdbc.driverClassName : We use mysql as database. Here, it will be com.mysql.jdbc.Driver
    - jdbc.url: Database url
    - jdbc.username & jdbc.password: MySQL user name and password
2. config.properties
    - oncotree.api: [OncoTree service](http://oncotree.info/). Default: http://oncotree.info/api/

## Build the WAR file

### Choose profile

1. `enterprise`: includes public and private APIs
2. `public-api`: includes only public API endpoints
3. `image-build`: uses Jib to generate a docker image and push to DockerHub

> **_NOTE:_** We deprecated the legacy `public` and `curate` profiles.

`mvn clean install -P <profile(s)> -DskipTests=true`

The WAR file is under `/web/target/`

### MCP endpoint

The enterprise build contains a [Model Context Protocol](https://modelcontextprotocol.io) endpoint at `POST /api/v1/mcp`
(protocol version `2025-11-25`, Streamable HTTP, one JSON response per request, no SSE or sessions). It is **off by default**:

| Property | Default | Meaning |
| --- | --- | --- |
| `mcp.enabled` | `false` | Set to `true` to register the endpoint. Only enable it on the gateway-fronted deployment; authentication, rate limiting and usage counting are done by the gateway. |
| `mcp.gateway_secret` | _(none)_ | Shared secret the oncokb-public gateway sends in the `X-OncoKB-Gateway-Token` header. Required when `mcp.enabled=true`: unset, blank, shorter than 32 characters, or containing anything but visible ASCII (or a comma) stops startup (the error names the property, never the value). Every request to `/api/v1/mcp`, any method, without exactly one matching header gets 403 with a JSON-RPC error (`id: null`) and no CORS headers. Compared in constant time and never logged. Set it from a secret (e.g. `-Dmcp.gateway_secret=...` in the manifest args, value from a k8s Secret), identical to the gateway's. Not read when MCP is off. |
| `mcp.allowed_origins` | _(empty)_ | Comma-separated browser origins allowed to call the endpoint, each exactly a concrete `http(s)://host[:port]` (no trailing slash or path, port 1-65535); `*`, other wildcards and malformed entries fail startup. Requests without an `Origin` header are allowed; any other `Origin`, repeated `Origin` headers or a comma-joined value get 403. |
| `mcp.max_request_bytes` | `65536` | Largest accepted request body; larger requests get 413. |
| `mcp.max_result_bytes` | `32768` | Largest serialized tool result, error results included; values below `4096` stop startup. Larger results are cut deterministically (trailing array elements, then long strings) and carry a `truncation` object listing every cut; counts, `hasMore` and `nextOffset` are recomputed from what is left, so nothing is dropped silently. |

Properties can be set in `config.properties` or as JVM system properties (e.g. `-Dmcp.enabled=true`).
Request and response bodies on `/api/v1/mcp` are never logged, even with `org.mskcc` at DEBUG; only
the method, path and status lines are. The gene-list tools' `version` argument accepts only data
release names (`v4.25`, `v4.30_patch_1`), given as a JSON string; only omitting it selects the loaded data; archived release files are cached in memory by
(version, file name).
The `public-api` build never includes the MCP endpoint, regardless of these properties.

Clients can discover guide resources through `resources/list` and read them with `resources/read`:
`oncokb://guides/index`, `oncokb://guides/overview`, `oncokb://guides/evidence-levels`,
`oncokb://guides/tumor-types` and `oncokb://guides/pitfalls` (all `text/markdown`, loaded from the
classpath). The endpoint also advertises the `prompts` capability: `prompts/list` offers
`oncokb_overview` and `annotate_alteration`, and `prompts/get` returns their text templates.

The system prompt (the `initialize` result's `instructions`, which point clients at the overview
guide) is the Markdown file `web/src/main/resources/mcp/system-prompt.md`, and the two prompt texts
are `web/src/main/resources/mcp/prompts/<name>.md` (`{question}` is filled in from the prompt
argument). They are read from the classpath once at startup (guides are read when requested), so editing their
wording needs no Java change, only a rebuild. They are served as written except that trailing
whitespace (such as the final newline) is removed. When `mcp.enabled=true`, a missing, unreadable or
blank system prompt or prompt file stops startup with an error naming the file; deployments with MCP
disabled, and the `public-api` build, never read them. Keep the licensing paragraph identical in all
three files; `McpSystemPromptTest` checks it.

Tool output is shaped in the MCP layer only (REST responses are unchanged): annotation tools return a compact summary
with the highest-level therapeutic evidence rows, each labelled `sensitivity` or `resistance` (`treatmentLimit`, default 5), unless `detail: "full"` is passed; the cancer gene list and
curated gene tools are filtered (`hugoSymbols`, `geneTypes`) and paged (`limit` default 50, max 500; `offset`), with
curated gene evidence opt-in; and every result carries a `provenance` object (data version, oncokb.org links, citation,
research-use disclaimer).

Run the MCP tests without a database using:

```sh
mvn -B -pl web -am -Dtest='Mcp*Test' -Dsurefire.failIfNoSpecifiedTests=false test
```

The `-Dsurefire.failIfNoSpecifiedTests=false` flag applies across the reactor: it lets the
upstream `core` module skip when the filter matches nothing there, but it would also let `web`
pass if the filter matched zero MCP tests. Check the reported test counts rather than relying on
exit status alone; the flag does not weaken the MCP tests that do run.

#### Connecting an MCP client

> **Not live yet.** MCP will be available on beta first (`https://beta.oncokb.org/api/v1/mcp`), then
> production (`https://www.oncokb.org/api/v1/mcp`). The client snippets below are to be verified against
> beta before MCP is announced.

Users reach MCP through the oncokb-public gateway, never the core server directly. They need:

- an OncoKB account with **API access** and their **personal API token** from the account page
  (service-account tokens and the oncokb.org website token are rejected);
- an MCP client that can send a custom HTTP header, such as Claude Code, VS Code or Cursor.

Claude.ai and ChatGPT connectors, and other clients that only support OAuth sign-in, are not supported yet.

| | |
| --- | --- |
| URL | `https://www.oncokb.org/api/v1/mcp` |
| Transport | Streamable HTTP (plain JSON responses, no streaming) |
| Auth header | `Authorization: Bearer <your OncoKB API token>` |
| Protocol version | `2025-11-25` |

Keep the token in an environment variable rather than pasting it into config files:

```sh
export ONCOKB_API_TOKEN=<your token>
```

**Claude Code**

```sh
claude mcp add --transport http oncokb https://www.oncokb.org/api/v1/mcp \
  --header "Authorization: Bearer ${ONCOKB_API_TOKEN}"
```

This writes the expanded token into your Claude Code config. Use `--scope user` to make it available in
every project, and never use `--scope project`, which writes a file meant to be committed. Check it with
`claude mcp list`.

**VS Code** (`.vscode/mcp.json` or your user MCP configuration). VS Code prompts for the token and stores it
securely, so it isn't written to the file:

```json
{
  "inputs": [
    { "type": "promptString", "id": "oncokb-token", "description": "OncoKB API token", "password": true }
  ],
  "servers": {
    "oncokb": {
      "type": "http",
      "url": "https://www.oncokb.org/api/v1/mcp",
      "headers": { "Authorization": "Bearer ${input:oncokb-token}" }
    }
  }
}
```

**Cursor** (`~/.cursor/mcp.json` for all projects, or `.cursor/mcp.json` for one). Start Cursor from a shell
where `ONCOKB_API_TOKEN` is set:

```json
{
  "mcpServers": {
    "oncokb": {
      "url": "https://www.oncokb.org/api/v1/mcp",
      "headers": { "Authorization": "Bearer ${env:ONCOKB_API_TOKEN}" }
    }
  }
}
```

**Usage and errors.** Each successful tool call counts as one API call against the token's usage, the same as
one REST annotate call. Connecting, listing tools and failed calls don't count. Requests are rate-limited per
user.

| Status | Meaning |
| --- | --- |
| 401 | Missing, invalid, expired or revoked token |
| 403 | Token has no API access, or isn't a personal API token |
| 413 | Request too large |
| 429 | Rate limit reached |
| 502 / 504 | OncoKB unavailable or timed out; retry later |

**Token safety.** The API token grants full OncoKB API access, not just MCP. Don't commit MCP config files
that contain it or share screenshots of them. If a token may have leaked, revoke it from your account page
and create a new one.

**Terms of use.** OncoKB content returned through MCP is for research use. Clinical use requires an
applicable OncoKB license, content must not be redistributed, and it must not be used to train AI models.
Tool results are sent to the AI provider behind your assistant. Queries are sent to OncoKB, and some variant
lookups are resolved through genomenexus.org, so avoid patient-identifying information in questions. See the
[OncoKB terms](https://www.oncokb.org/terms).

## Run locally on VSCode

1. Download VSCode extension `Community Server Connector`
2. In VSCode sidebar, find `Servers` dropdown.
3. Right click `Community Server Connector` and choose `Create New Server`.
4. Either download Tomcat 8 on local machine or let CSC download for you.
5. Right click Tomcat server and choose `Add Deployment`. This is the WAR file generated in the previous step.
6. Edit the Tomcat server and add `"vm.install.path": "/path/to/java8"`.
7. Set `"args.override.boolean": "true"` to ensure VM override arguments are applied.
8. Append `-Dlog4j.configuration=\"file:/path/to/log4j.properties\"` to `"args.vm.override.string"` so Tomcat loads the correct Log4j configuration.
9. Start Tomcat server. Make sure to `Publish Server (Full)` to keep server synchronized with WAR file (if changes were made).
10. Test the endpoint by making a request to `http://localhost:8080/app/api/v1/info`

## Run with Docker containers

OncoKB™ is a precision oncology knowledge base developed at Memorial Sloan Kettering Cancer Center that contains biological and clinical information about genomic alterations in cancer. OncoKB uses [Genome Nexus](https://github.com/genome-nexus/genome-nexus) to annotate genomic change to protein change using OncoKB picked transcripts. By default, the API requests are sent to www.genomenexus.org for GRCh37 and grch38.genomenexus.org for GRCh38. However, you can choose to use a local version of Genome Nexus by following the instructions for [**Option A**](#option-a-with-local-installation-of-genome-nexus), otherwise follow instructions for [**Option B**](#option-b-without-local-installation-of-genome-nexus).

OncoKB docker compose file consists of the following services:

- OncoKB: provides variant annotations
- OncoKB Transcript: serves OncoKB metadata including gene, transcript, sequence, etc.
- Genome Nexus: provides annotation and interpretation of genetic variants in cancer
    - GRCh37 (optional):
        - gn-spring-boot: the backend service responsible for aggregating variant annotations from various sources
        - gn-mongo: variants fetched from external resources and small static data are cached in the MongoDB database
        - gn-vep: is a spring boot REST wrapper service for [VEP](https://github.com/Ensembl/ensembl-vep) using GRCh37 data
    - GRCh38 (optional):
        - gn-spring-boot-grch38: same as `gn-spring-boot` service, however the VEP URL points to `gn-vep-grch38`
        - gn-mongo-grch38: contains static data relevant to GRCh38
        - gn-vep-grch38: a spring boot REST wrapper service for VEP using GRCh38 data

### Option A: With Local installation of Genome Nexus

For this option, you need to download the VEP cache, which is used in the `gn-vep` and `gn-vep-grch38` services. We have pre-downloaded the VEP data and saved them to our AWS S3 Bucket. If interested, here are the instructions we followed to [download the Genome Nexus VEP Cache](https://github.com/genome-nexus/genome-nexus-vep/blob/master/README.md#create-vep-cache).

1. OncoKB requires a MySQL server with the `oncokb` and `oncokb-transcript` data dumps imported into two separate schemas. This step must be completed before continuing the installation process. Reach out to contact@oncokb.org to get access to the data dump. See [How to setup MySQL Server](#how-to-setup-mysql-server) and [Importing the OncoKB data dumps](#importing-the-oncokb-data-dumps).

2. Follow the [Genome Nexus VEP instructions](https://github.com/genome-nexus/genome-nexus-vep) for downloading and setting up the VEP MySQL server.

3. Run docker-compose to create containers.
    ```
    docker-compose --profile genome-nexus up -d
    ```
    **Note:** The --profile argument is used as a way to selectively enable services. Services with the genome-nexus profile will only be spun up when the profile is specified.

### Option B: Without local installation of Genome Nexus

1. OncoKB requires a MySQL server with the `oncokb` and `oncokb-transcript` data dumps imported into two separate schemas. This step must be completed before continuing the installation process. Reach out to contact@oncokb.org to get access to the data dump. See [How to setup MySQL Server](#how-to-setup-mysql-server) and [Importing the OncoKB data dumps](#importing-the-oncokb-data-dumps).
2. Remove `-Dgenome_nexus.grch37.url` and `-Dgenome_nexus.grch38.url` properties from the `oncokb` service.
3. Run docker-compose to spin up oncokb and oncokb-transcript services
    ```
    docker-compose up -d
    ```

#### Compatibility Matrix

> [!WARNING]
> To reduce costs, future Docker Hub images for `oncokb` and `oncokb-transcript`
> will be hosted under the MSKCC Docker Hub organization. You can find their
> new locations here:
>
> - [mskcc/oncokb](https://hub.docker.com/repository/docker/mskcc/oncokb/general)
> - [mskcc/oncokb-transcript](https://hub.docker.com/repository/docker/mskcc/oncokb-transcript/general)

> [!WARNING]
> OncoKB uses a native password for MySQL. If you use MySQL 8.1
> or above you must configure native passwords enabled as they no longer are
> enabled by default.

| oncokb           | oncokb-transcript | gn-spring-boot | gn-mongo | genome-nexus-vep | MySQL  | Redis  | Oncokb Data |
| ---------------- | ----------------- | -------------- | -------- | ---------------- | ------ | ------ | ----------- |
| v3.x.x           | v0.9.4            | >=v1.x.x       | v0.x     | >=v0.0.1         | v8.0.x | v7.x.x | v4.x.x      |
| v4.x.x           | v0.9.4            | >=v1.x.x       | v0.x     | >=v0.0.1         | v8.0.x | v7.x.x | v5.x.x      |
| v5.0.x-rc        | v0.9.4            | >=v1.x.x       | v0.x     | >=v0.0.1         | v8.0.x | v7.x.x | v6.x.x      |
| v5.x.x           | v0.9.4            | >=v1.x.x       | v0.x     | >=v0.0.1         | v8.0.x | v7.x.x | v6.x.x      |
| v6.0.x - v6.11.x | v0.9.4            | >=v1.x.x       | v0.x     | >=v0.0.1         | v8.0.x | v7.x.x | v7.0 - v7.6 |
| >=v6.12.0        | v0.9.4            | >=v1.x.x       | v0.x     | >=v0.0.1         | v8.0.x | v7.x.x | >=v7.7      |

> [!WARNING]
> `v5.0.x-rc` is a pre-release with known bugs. Do not deploy this version; stay on a stable release until a stable v5.x.x build is available.
> `v6.3.0` contains a known bug with germline HGVSg and genomic change endpoints. Please use 6.4.0+
> OncoKB data `v7.7` renames fusion nomenclature and requires `oncokb` `v6.12.0` or later. Earlier `v6.x.x` releases are not compatible with `v7.7`+ data.

### Additional Information

#### How to make software release

1. Set the release bump in `.version-level` to one of `major`, `minor`, or `patch`, then push to `master`.
2. The `after-master-commit` workflow will update `release-drafter.yml` and bump `pom.xml` to the next version accordingly.
3. A draft release will be created by Release Drafter; when ready, publish the draft to cut the release and tag.

Examples:

- `.version-level` = `major` → next major release (e.g., 6.0.0).
- `.version-level` = `minor` → next minor release (e.g., 5.1.0).
- `.version-level` = `patch` → next patch release (e.g., 5.0.1).

Caveat for prereleases:
If you use a prerelease value (e.g., `(major|minor|patch)-rc.1`), the workflows will append the suffix to `pom.xml` but the Release Drafter draft tag/name will not include the `-rc` suffix. You must manually adjust the draft tag/name when publishing the release.

Examples with prerelease:

- `.version-level` = `major-rc.1` → pom bumps to next major with `-rc.1`; adjust the draft release tag/name manually to include `-rc.1`.
- `.version-level` = `minor-rc.1` → pom bumps to next minor with `-rc.1`; adjust the draft release tag/name manually to include `-rc.1`.
- `.version-level` = `patch-rc` → pom bumps to next patch with `-rc`; adjust the draft release tag/name manually.

#### Running unit tests

1. Continue to use `mvn test` command that connects to a local MySQL server defined in database.properties file. Note that some test cases will insert dummy data, so make sure the database is not used for any downstream workflows.
2. Run tests using docker-compose by running `sh unit_test/scripts/run_docker_test.sh`. Make sure to add a mysql data dump file under `unit_test/mysql_dumps`

#### Generating oncokb-transcript token

The docker compose file has a pre-generated oncokb-transcript [JWT](https://jwt.io/introduction) token, which is required to make API requests to the oncokb-transcript service. To generate the JWT token, go to the https://jwt.io/ website and follow these instructions:

1. Add the `auth` key and set it to `ROLE_ADMIN` to grant roles. The `payload` section should look something like this:
    ```
    {
        "sub": "1234567890",
        "name": "John Doe",
        "auth":"ROLE_ADMIN",
        "iat": 1516239022
    }
    ```
2. In the `Verify Signature` section, check the box `secret base64 encoded`. Copy and paste the [oncokb-transcript base64 secret](https://github.com/oncokb/oncokb-transcript/blob/master/src/main/resources/config/application-prod.yml#L106) into the input box.
    - You can also change the default base64 secret used for encoding by generating a base64 string and add the environment variable, `JHIPSTER_SECURITY_AUTHENTICATION_JWT_BASE64_SECRET: <new-base64-string>`, to oncokb-transcript.
3. Replace `-Doncokb_transcript.token` with the JWT token you generated.

#### Generating new VEP data

## Genome Nexus >=2.0.0

1. Follow the instructions from [genome-nexus-vep](https://github.com/genome-nexus/genome-nexus-vep) to download the Ensembl Data and set up a MySQL database.
2. Modify the following environment variables for your Genome Nexus VEP deployment to point to your newly created database:
    - MYSQL_USER
    - MYSQL_PASSWORD
    - MYSQL_HOST
    - MYSQL_PORT

## Genome Nexus <2.0.0

OncoKB predownloads VEP data and saves it to AWS S3 bucket. These steps are for OncoKB developers and show how to download and upload new Ensembl VEP data to S3. However, you can follow along and
save VEP data to your own S3 bucket.

1. Change Ensembl image in genome-nexus-vep [Dockerfile](https://github.com/genome-nexus/genome-nexus-vep/blob/8479402d4f9db8236ab297f7cea6aada43f98574/Dockerfile#L7) to desired version
1. [Follow instructions](https://github.com/genome-nexus/genome-nexus-vep/blob/master/README.md#create-vep-cache) to download VEP cache files and FASTA files for GRCh37 and GRCh38.
1. After downloading your directory should like:

```
VEP_CACHE/
├─ homo_sapiens/
│  ├─ 98_GRCh37/
│  ├─ 98_GRCh38/
```

3. Zip the files

```
tar cf 98_GRCh37.tar homo_sapiens/98_GRCh37
tar cf 98_GRCh38.tar homo_sapiens/98_GRCh38
```

4. Go to AWS S3 webpage and under `oncokb/gn-vep-data/`, create two folders:

```
98_GRCh37/
98_GRCh38/
```

5. Upload `tar` files to corresponding S3 folders
6. Make the two S3 folders (`oncokb/gn-vep-data/98_GRCh37/` and `oncokb/gn-vep-data/98_GRCh38/`) publicly accessible
7. Update `gn-vep` and `gn-vep-grch38` services in `docker-compose.yml`

```
Modify environment variable to point to the new FASTA file

gn-vep
VEP_FASTAFILERELATIVEPATH=homo_sapiens/98_GRCh37/Homo_sapiens.GRCh37.75.dna.primary_assembly.fa.gz

gn-vep-grch38
VEP_FASTAFILERELATIVEPATH=homo_sapiens/98_GRCh38/Homo_sapiens.GRCh38.dna.toplevel.fa.gz
```

7. Modify [Dockerfile line](https://github.com/genome-nexus/genome-nexus-vep/blob/master/Dockerfile#LL7C2-L7C2) in [genome-nexus-vep](https://github.com/genome-nexus/genome-nexus-vep) to use the new Ensembl VEP image. As of 4/28/2023, genome-nexus-vep uses `ensemblorg/ensembl-vep:release_98.3`.
8. Push new genome-nexus-vep image to DockerHub
9. Change the image for both `gn-vep` and `gn-vep-grch38` to the image built in step 7.

## How to setup MySQL Server

### Option A: MySQL Docker Container

1. Create a Docker network
   `docker network create mysql-test-network`

2. Run MySQL container and attach to the network
   `docker run --name my-mysql -e MYSQL_ROOT_PASSWORD=root -p 3307:3306 --network mysql-test-network -d mysql:8`
   We suggest using MySQL 8 since that is what we use in production.

3. If you already have a MySQL Docker container running, follow the steps to add network (otherwise skip)

```
docker stop my-mysql
docker network connect mysql-test-network my-mysql
docker start my-mysql
```

4. Update docker-compose file

```
# Add networks to each service
services:
    oncokb:
        networks:
            - mysql-test-network
        ...
    oncokb-transcript:
        networks:
            - mysql-test-network
        ...
# Declare external network that MySQL container is connected to
networks:
  mysql-test-network:
    external: true
```

5. Now, the container is connected to the `mysql-test-network` network, and other containers on the same network can communicate with it using its container name (my-mysql).

```
#JDBC URL
jdbc:mysql://my-mysql:3306/oncokb_core?useUnicode=yes&characterEncoding=UTF-8&useSSL=false
```

### Option B: Local MySQL Server

1. Follow MySQL [documentation](https://dev.mysql.com/doc/mysql-installation-excerpt/8.0/en/installing.html)

2. On MacOS and Windows, you can use [host.docker.internal](https://docs.docker.com/desktop/networking/#i-want-to-connect-from-a-container-to-a-service-on-the-host) to point docker containers to MySQL server running on local machine.

```
#JDBC URL
jdbc:mysql://host.docker.internal:3306/oncokb_core?useUnicode=yes&characterEncoding=UTF-8&useSSL=false
```

### Importing the OncoKB data dumps

The OncoKB data download contains two SQL files. Each one belongs to a different Docker image and must be imported into its own schema:

| SQL file                     | Docker image        |
| ---------------------------- | ------------------- |
| `oncokb_vX_X.sql`            | `oncokb`            |
| `oncokb-transcript_vX_X.sql` | `oncokb-transcript` |

> [!IMPORTANT]
> The SQL files do not create or select a schema. You must create a schema for each file yourself and import the file into it. If you import a file without selecting a schema, MySQL fails with `ERROR 1046 (3D000): No database selected`.

## Questions?

The best way is to send an email to contact@oncokb.org so all our team members can help.
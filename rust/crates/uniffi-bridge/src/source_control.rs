//! Control de código fuente: lo que ValCode le pide a Git y cómo se cuenta el resultado.
//!
//! Git corre en Termux. Sin agente se usa el del sistema, que en Android no existe y en un PC sirve
//! para las pruebas.

use core_l10n::t;
use std::collections::{BTreeMap, HashMap};
use std::path::Path;
use std::sync::Arc;

use core_protocol::{OneshotOutput, OneshotSpec, RuntimeBackend};

use crate::git::{
    branch_name, clone_folder, exact_path, explain_failure, parse_branches, parse_git_status, parse_unified_diff_markers,
    repository_root, shell_word, untrusted_folder, GitFailure, ParsedGitFile, BRANCH_ARGS, STATUS_ARGS,
};
use crate::{ValCodeEngine, ValCodeError};

const QUICK_MS: u64 = 8_000;
/// Un commit puede lanzar las comprobaciones del proyecto.
const COMMIT_MS: u64 = 60_000;
const NETWORK_MS: u64 = 120_000;
const CLONE_MS: u64 = 900_000;

/// Entra en GitHub con un código en el navegador y deja Git listo para usar esa cuenta.
const GITHUB_LOGIN: &str = "{ command -v gh >/dev/null || pkg install -y gh; } && \
    gh auth login --hostname github.com --git-protocol https --web && gh auth setup-git";

#[derive(Debug, Clone, uniffi::Record)]
pub struct GitFileChangeDto {
    pub rel_path: String,
    pub full_path: String,
    pub status_code: String,
    /// Cómo se llamaba antes, si se renombró.
    pub original_path: Option<String>,
}

impl From<ParsedGitFile> for GitFileChangeDto {
    fn from(file: ParsedGitFile) -> Self {
        Self {
            rel_path: file.rel_path,
            full_path: file.full_path,
            status_code: file.status_code,
            original_path: file.original_path,
        }
    }
}

/// Si hay algo que enseñar de Git en la carpeta abierta y, si no, qué lo impide.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum GitAvailabilityDto {
    Ready,
    NoRepository,
    /// La carpeta es de otro dueño y Git no se fía: pasa en el almacenamiento compartido.
    Untrusted,
    NotInstalled,
    /// Termux no puede entrar en la carpeta: es de las que guarda ValCode para sí.
    OutOfReach,
    /// Termux no contesta.
    Unreachable,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct GitStatusDto {
    pub availability: GitAvailabilityDto,
    pub branch: String,
    /// La rama del servidor a la que se suben los cambios; vacío si no tiene.
    pub upstream: String,
    pub has_commits: bool,
    /// El mensaje que Git propone para una fusión a medias; `None` si no hay ninguna.
    pub merge_message: Option<String>,
    pub ahead: u32,
    pub behind: u32,
    pub staged: Vec<GitFileChangeDto>,
    pub unstaged: Vec<GitFileChangeDto>,
    pub untracked: Vec<GitFileChangeDto>,
    /// Caminos completos; los de carpetas acaban en `/`.
    pub ignored: Vec<String>,
}

impl GitStatusDto {
    fn missing(availability: GitAvailabilityDto) -> Self {
        Self {
            availability,
            branch: String::new(),
            upstream: String::new(),
            has_commits: false,
            merge_message: None,
            ahead: 0,
            behind: 0,
            staged: Vec::new(),
            unstaged: Vec::new(),
            untracked: Vec::new(),
            ignored: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct GitBranchDto {
    pub name: String,
    /// Solo está en el servidor: elegirla la trae.
    pub is_remote: bool,
    pub is_current: bool,
    pub last_commit_seconds: i64,
    pub subject: String,
}

/// Los caminos van desde la raíz del repositorio.
#[derive(Debug, Clone, uniffi::Enum)]
pub enum GitActionDto {
    Init,
    TrustFolder,
    /// Clona en la carpeta en la que se pide.
    Clone { url: String },
    Stage { paths: Vec<String> },
    StageAll,
    Unstage { paths: Vec<String> },
    UnstageAll,
    /// Vuelve a lo preparado, o al último commit.
    Discard { paths: Vec<String> },
    /// Borra archivos que Git no conoce.
    DeleteNew { paths: Vec<String> },
    /// Con `everything` se prepara antes todo lo cambiado.
    Commit { message: String, everything: bool },
    SetIdentity { name: String, email: String },
    AddRemote { url: String },
    Fetch,
    Pull,
    Push,
    /// Bajar y después subir.
    Sync,
    /// Primera subida de una rama.
    Publish,
    Switch { branch: String, is_remote: bool },
    CreateBranch { name: String },
    /// Trae a la rama actual lo que tiene otra.
    Merge { branch: String },
    /// Deja todo como estaba antes de una fusión a medias.
    AbortMerge,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum GitOutcomeKindDto {
    Done,
    Failed,
    /// Hay que entrar en el servidor: `command` lo hace en la terminal.
    NeedsLogin,
    /// Falta decir quién firma los commits.
    NeedsIdentity,
    /// El repositorio no está unido a ninguno en internet.
    NeedsRemote,
    Conflicts,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct GitOutcomeDto {
    pub kind: GitOutcomeKindDto,
    pub message: String,
    pub command: Option<String>,
    /// Lo que creó `Clone`.
    pub folder: Option<String>,
}

impl GitOutcomeDto {
    fn new(kind: GitOutcomeKindDto, message: impl Into<String>) -> Self {
        Self { kind, message: message.into(), command: None, folder: None }
    }

    fn done(message: impl Into<String>) -> Self {
        Self::new(GitOutcomeKindDto::Done, message)
    }
}

/// Lo que devuelve cada paso: su salida, o el resultado que ya se le puede enseñar a la persona.
type Step = Result<String, GitOutcomeDto>;

#[uniffi::export]
impl ValCodeEngine {
    pub fn git_status(&self, workspace_root: String) -> GitStatusDto {
        use GitAvailabilityDto::{NoRepository, NotInstalled, OutOfReach, Unreachable, Untrusted};
        let status = match self.run_git(&workspace_root, &STATUS_ARGS, QUICK_MS) {
            Ok(status) => status,
            Err(ValCodeError::AgentError { detail }) if !detail.contains("Error ejecutando") => {
                return GitStatusDto::missing(Unreachable)
            }
            Err(_) => return GitStatusDto::missing(NotInstalled),
        };
        if status.exit_code != 0 {
            let told = String::from_utf8_lossy(&status.stderr);
            return GitStatusDto::missing(if untrusted_folder(&told).is_some() {
                Untrusted
            } else if told.contains("cannot change to") {
                OutOfReach
            } else {
                NoRepository
            });
        }
        // La segunda línea solo sale si hay una fusión a medias.
        let Ok(answer) = self.run_git(&workspace_root, &["rev-parse", "--show-prefix", "--revs-only", "MERGE_HEAD"], QUICK_MS) else {
            return GitStatusDto::missing(Unreachable);
        };
        let answer = String::from_utf8_lossy(&answer.stdout);
        let (prefix, merged) = answer.split_once('\n').unwrap_or((&answer, ""));
        let root = repository_root(&workspace_root, prefix);
        let parsed = parse_git_status(&root, &String::from_utf8_lossy(&status.stdout));
        let to_dto = |list: Vec<ParsedGitFile>| list.into_iter().map(GitFileChangeDto::from).collect();
        GitStatusDto {
            availability: GitAvailabilityDto::Ready,
            branch: parsed.branch,
            upstream: parsed.upstream,
            has_commits: parsed.has_commits,
            merge_message: (!merged.trim().is_empty()).then(|| self.merge_message(&workspace_root)),
            ahead: parsed.ahead,
            behind: parsed.behind,
            staged: to_dto(parsed.staged),
            unstaged: to_dto(parsed.unstaged),
            untracked: to_dto(parsed.untracked),
            ignored: parsed.ignored,
        }
    }

    pub fn git_branches(&self, workspace_root: String) -> Result<Vec<GitBranchDto>, ValCodeError> {
        let out = self.run_git(&workspace_root, &BRANCH_ARGS, QUICK_MS)?;
        Ok(parse_branches(&String::from_utf8_lossy(&out.stdout))
            .into_iter()
            .map(|branch| GitBranchDto {
                name: branch.name,
                is_remote: branch.is_remote,
                is_current: branch.is_current,
                last_commit_seconds: branch.last_commit,
                subject: branch.subject,
            })
            .collect())
    }

    /// Hace lo que se pide y cuenta cómo fue. Lo de la red puede tardar: no va en el hilo de lo demás.
    pub fn git_run(&self, workspace_root: String, action: GitActionDto) -> GitOutcomeDto {
        self.git_steps(&workspace_root, action).unwrap_or_else(|outcome| outcome)
    }

    pub fn git_refresh_file_markers(&self, doc_id: u64, workspace_root: String) -> Result<u32, ValCodeError> {
        let file_path = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: doc_id.to_string(),
            })?;
            match entry.doc.file_path() {
                Some(p) => p.to_owned(),
                None => return Ok(0),
            }
        };
        let Ok(out) = self.run_git(&workspace_root, &["diff", "-U0", "HEAD", "--", &file_path], QUICK_MS) else {
            return Ok(0);
        };
        let markers = if out.exit_code == 0 {
            parse_unified_diff_markers(&String::from_utf8_lossy(&out.stdout))
        } else {
            HashMap::new()
        };
        let count = markers.len() as u32;
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(entry) = guard.docs.get_mut(&doc_id) {
            entry.marks_stamp += u64::from(entry.git_markers != markers);
            entry.git_markers = markers;
        }
        Ok(count)
    }
}

impl ValCodeEngine {
    fn git_steps(&self, root: &str, action: GitActionDto) -> Result<GitOutcomeDto, GitOutcomeDto> {
        let quick = |args: &[&str]| self.git_step(root, args, QUICK_MS, None);
        let on_paths = |args: &[&str], paths: &[String]| {
            let exact: Vec<String> = paths.iter().map(|path| exact_path(path)).collect();
            let args: Vec<&str> = args.iter().copied().chain(["--"]).chain(exact.iter().map(String::as_str)).collect();
            quick(&args)
        };
        let done = |message: &str| GitOutcomeDto::done(message);
        Ok(match action {
            GitActionDto::Init => {
                // Como VS Code: «main», salvo que la persona haya elegido otro nombre.
                let has_choice = self.run_git(root, &["config", "init.defaultBranch"], QUICK_MS).is_ok_and(|out| out.exit_code == 0);
                quick(if has_choice { &["init"] } else { &["init", "-b", "main"] })?;
                done(t!("Repositorio creado"))
            }
            GitActionDto::TrustFolder => {
                let answer = self.run_git(root, &["status"], QUICK_MS).map_err(failed)?;
                if let Some(folder) = untrusted_folder(&String::from_utf8_lossy(&answer.stderr)) {
                    quick(&["config", "--global", "--add", "safe.directory", folder])?;
                }
                done(t!("Git ya confía en esta carpeta"))
            }
            GitActionDto::Clone { url } => {
                let url = url.trim();
                let folder = clone_folder(url)
                    .filter(|_| !url.starts_with('-'))
                    .ok_or_else(|| GitOutcomeDto::new(GitOutcomeKindDto::Failed, t!("Esa dirección no es de un repositorio.")))?;
                let retry = format!("git clone {}", shell_word(url));
                self.git_step(root, &["clone", "--", url, folder], CLONE_MS, Some(&retry))?;
                GitOutcomeDto {
                    folder: Some(format!("{}/{folder}", root.trim_end_matches('/'))),
                    ..done(&t!("Se clonó «{0}»", folder))
                }
            }
            GitActionDto::Stage { paths } => {
                on_paths(&["add", "-A"], &paths)?;
                done("")
            }
            GitActionDto::StageAll => {
                quick(&["add", "-A", "--", ":/"])?;
                done("")
            }
            GitActionDto::Unstage { paths } => {
                // Sin ningún commit no hay a qué volver: el archivo deja de estar en la lista.
                on_paths(&["restore", "--staged"], &paths).or_else(|_| on_paths(&["rm", "--cached", "-r"], &paths))?;
                done("")
            }
            GitActionDto::UnstageAll => {
                quick(&["reset", "-q"])?;
                done("")
            }
            GitActionDto::Discard { paths } => {
                on_paths(&["restore"], &paths)?;
                done(t!("Cambios descartados"))
            }
            GitActionDto::DeleteNew { paths } => {
                on_paths(&["clean", "-f", "-d"], &paths)?;
                done(t!("Archivos borrados"))
            }
            GitActionDto::Commit { message, everything } => {
                if everything {
                    quick(&["add", "-A", "--", ":/"])?;
                }
                let out = self.git_step(root, &["commit", "-m", message.trim()], COMMIT_MS, None)?;
                done(out.lines().next().unwrap_or(t!("Commit creado")))
            }
            GitActionDto::SetIdentity { name, email } => {
                quick(&["config", "--global", "user.name", name.trim()])?;
                quick(&["config", "--global", "user.email", email.trim()])?;
                done("")
            }
            GitActionDto::AddRemote { url } => {
                let url = url.trim();
                if clone_folder(url).is_none() || url.starts_with('-') {
                    return Err(GitOutcomeDto::new(GitOutcomeKindDto::Failed, t!("Esa dirección no es de un repositorio.")));
                }
                quick(&["remote", "add", "origin", url])?;
                done("")
            }
            GitActionDto::Fetch => {
                self.git_step(root, &["fetch", "--all"], NETWORK_MS, Some("git fetch"))?;
                done(t!("Se miró si hay cambios en el servidor"))
            }
            GitActionDto::Pull => done(&self.pull(root)?),
            GitActionDto::Push => {
                self.push(root)?;
                done(t!("Cambios subidos"))
            }
            GitActionDto::Sync => {
                let pulled = self.pull(root)?;
                if self.git_status(root.to_owned()).ahead == 0 {
                    done(&pulled)
                } else {
                    self.push(root)?;
                    done(t!("Cambios sincronizados"))
                }
            }
            GitActionDto::Publish => {
                let remotes = quick(&["remote"])?;
                let names = || remotes.lines().map(str::trim).filter(|name| !name.is_empty());
                let Some(remote) = names().find(|name| *name == "origin").or_else(|| names().next()) else {
                    return Err(GitOutcomeDto::new(
                        GitOutcomeKindDto::NeedsRemote,
                        t!("Este repositorio aún no está unido a ninguno en internet."),
                    ));
                };
                let retry = format!("git push -u {} HEAD", shell_word(remote));
                self.git_step(root, &["push", "-u", remote, "HEAD"], NETWORK_MS, Some(&retry))?;
                done(t!("Rama publicada"))
            }
            GitActionDto::Switch { branch, is_remote } => {
                if is_remote {
                    quick(&["switch", "--track", &branch])?;
                } else {
                    quick(&["switch", &branch])?;
                }
                let name = branch.split_once('/').filter(|_| is_remote).map_or(&*branch, |(_, name)| name);
                done(&t!("Ahora estás en «{0}»", name))
            }
            GitActionDto::CreateBranch { name } => {
                let name = branch_name(&name);
                quick(&["switch", "-c", &name])?;
                done(&t!("Se creó la rama «{0}»", name))
            }
            GitActionDto::Merge { branch } => {
                if branch.starts_with('-') {
                    return Err(GitOutcomeDto::new(GitOutcomeKindDto::Failed, t!("Ese nombre no vale para una rama.")));
                }
                let said = self.git_step(root, &["merge", &branch], COMMIT_MS, None)?;
                if said.contains("Already up to date") {
                    done(&t!("Esta rama ya tiene todo lo de «{0}»", branch))
                } else {
                    done(&t!("Se fusionó «{0}»", branch))
                }
            }
            GitActionDto::AbortMerge => {
                quick(&["merge", "--abort"])?;
                done(t!("Se anuló la fusión"))
            }
        })
    }

    /// Lo que Git dejó escrito para el commit de una fusión, sin sus comentarios.
    fn merge_message(&self, root: &str) -> String {
        let path = self.run_git(root, &["rev-parse", "--git-path", "MERGE_MSG"], QUICK_MS).map(|out| out.stdout).unwrap_or_default();
        let path = Path::new(root).join(String::from_utf8_lossy(&path).trim());
        let text = self.read_bytes(&path.to_string_lossy()).unwrap_or_default();
        let text = String::from_utf8_lossy(&text);
        text.lines().filter(|line| !line.starts_with('#')).collect::<Vec<_>>().join("\n").trim().to_owned()
    }

    fn pull(&self, root: &str) -> Step {
        let first = self.run_git(root, &["pull"], NETWORK_MS).map_err(failed)?;
        // Hay commits en los dos lados y nadie eligió cómo juntarlos: se combinan, lo de siempre en Git.
        let is_undecided = String::from_utf8_lossy(&first.stderr).contains("Need to specify how to reconcile divergent branches");
        let out = if is_undecided { self.run_git(root, &["pull", "--no-rebase"], NETWORK_MS).map_err(failed)? } else { first };
        let said = outcome_of(out, Some("git pull"))?;
        Ok(if said.contains("Already up to date") { t!("Ya estaba al día") } else { t!("Cambios bajados") }.to_owned())
    }

    fn push(&self, root: &str) -> Step {
        self.git_step(root, &["push"], NETWORK_MS, Some("git push"))
    }

    /// Una orden de Git. `retry` es la que habría que dar en la terminal si el servidor pide entrar.
    fn git_step(&self, root: &str, args: &[&str], timeout_ms: u64, retry: Option<&str>) -> Step {
        outcome_of(self.run_git(root, args, timeout_ms).map_err(failed)?, retry)
    }

    pub(crate) fn run_git(&self, folder: &str, args: &[&str], timeout_ms: u64) -> Result<OneshotOutput, ValCodeError> {
        let (runtime, agent) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            (Arc::clone(&guard.runtime), guard.agent.as_ref().filter(|c| c.is_connected()).cloned())
        };
        let env: BTreeMap<String, String> = [
            // Nadie puede contestarle: si le falta la contraseña o un mensaje, que falle en vez de esperar.
            ("GIT_TERMINAL_PROMPT", "0"),
            ("GIT_EDITOR", "true"),
            ("GIT_MERGE_AUTOEDIT", "no"),
            // Mirar el estado no debe estorbar a un `git` de la terminal.
            ("GIT_OPTIONAL_LOCKS", "0"),
            // Los avisos se reconocen por su texto en inglés.
            ("LANGUAGE", "en"),
        ]
        .map(|(name, value)| (name.to_owned(), value.to_owned()))
        .into();

        // Con `-C` es Git quien dice si no puede entrar; si falla el arranque, es que no está instalado.
        let inside = ["-C", folder];
        let args = inside.iter().chain(args);
        if let Some(client) = agent {
            let spec = OneshotSpec {
                cmd: "git".to_owned(),
                args: args.map(|arg| (*arg).to_owned()).collect(),
                cwd: None,
                env,
                stdin_data: None,
                timeout_ms,
            };
            return runtime
                .block_on(client.exec_oneshot(spec))
                .map_err(|e| ValCodeError::AgentError { detail: e.to_string() });
        }
        let output = std::process::Command::new("git")
            .args(args)
            .envs(env)
            .stdin(std::process::Stdio::null())
            .output()
            .map_err(|e| ValCodeError::IoError { detail: format!("git local no disponible: {e}") })?;
        Ok(OneshotOutput {
            exit_code: output.status.code().unwrap_or(-1),
            stdout: output.stdout,
            stderr: output.stderr,
        })
    }
}

fn failed(error: ValCodeError) -> GitOutcomeDto {
    let detail = error.to_string();
    let message = if detail.contains("Timeout") {
        t!("Git tardó demasiado y se canceló.").to_owned()
    } else if detail.contains("Error ejecutando") || detail.contains("git local no disponible") {
        t!("Falta Git en Termux. Instálalo con «pkg install git».").to_owned()
    } else {
        t!("Termux no contestó: {0}", detail)
    };
    GitOutcomeDto::new(GitOutcomeKindDto::Failed, message)
}

fn outcome_of(out: OneshotOutput, retry: Option<&str>) -> Step {
    let stdout = String::from_utf8_lossy(&out.stdout).into_owned();
    if out.exit_code == 0 {
        return Ok(stdout);
    }
    let failure = explain_failure(&stdout, &String::from_utf8_lossy(&out.stderr));
    Err(match failure {
        GitFailure::NeedsLogin { is_github: true } => GitOutcomeDto {
            command: Some(GITHUB_LOGIN.to_owned()),
            ..GitOutcomeDto::new(
                GitOutcomeKindDto::NeedsLogin,
                t!("GitHub necesita saber quién eres. En la terminal saldrá un código para escribirlo en el navegador; después, repite lo que estabas haciendo."),
            )
        },
        GitFailure::NeedsLogin { is_github: false } => GitOutcomeDto {
            command: retry.map(str::to_owned),
            ..GitOutcomeDto::new(
                GitOutcomeKindDto::NeedsLogin,
                t!("El servidor pide tu contraseña o tu clave. Puedes hacerlo desde la terminal, donde Git te la preguntará."),
            )
        },
        GitFailure::NeedsIdentity => {
            GitOutcomeDto::new(GitOutcomeKindDto::NeedsIdentity, t!("Falta decir quién firma los commits."))
        }
        GitFailure::NeedsRemote => GitOutcomeDto::new(
            GitOutcomeKindDto::NeedsRemote,
            t!("Este repositorio aún no está unido a ninguno en internet."),
        ),
        GitFailure::Conflicts => GitOutcomeDto::new(
            GitOutcomeKindDto::Conflicts,
            t!("Hay conflictos: abre cada archivo, deja lo que quieras conservar y prepáralo con «+»."),
        ),
        GitFailure::Other(text) => GitOutcomeDto::new(GitOutcomeKindDto::Failed, text),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Prepara un repositorio con quien firma, sin tocar la configuración de la persona.
    fn repository(engine: &ValCodeEngine, folder: &Path) -> Option<String> {
        std::fs::create_dir_all(folder).unwrap();
        let folder = folder.to_string_lossy().into_owned();
        let git = |args: &[&str]| engine.run_git(&folder, args, QUICK_MS).is_ok_and(|out| out.exit_code == 0);
        // Sin Git no hay nada que comprobar.
        (git(&["init", "-q", "-b", "main"]) && git(&["config", "user.name", "Ana"]) && git(&["config", "user.email", "ana@example.com"]))
            .then_some(folder)
    }

    fn run(engine: &ValCodeEngine, folder: &str, action: GitActionDto) -> GitOutcomeDto {
        engine.git_run(folder.to_owned(), action)
    }

    fn commit(engine: &ValCodeEngine, folder: &str, file: &str, text: &str) {
        std::fs::write(Path::new(folder).join(file), text).unwrap();
        let outcome = run(engine, folder, GitActionDto::Commit { message: format!("Cambia {file}"), everything: true });
        assert_eq!(outcome.kind, GitOutcomeKindDto::Done, "{}", outcome.message);
    }

    #[test]
    fn a_folder_inside_a_repository_sees_and_stages_its_files() {
        let dir = tempfile::tempdir().unwrap();
        let engine = ValCodeEngine::new().unwrap();
        if repository(&engine, dir.path()).is_none() {
            return;
        }
        let app = dir.path().join("app");
        std::fs::create_dir_all(app.join("nueva")).unwrap();
        std::fs::write(dir.path().join(".gitignore"), "*.log\n").unwrap();
        for name in ["piñata [1].py", "nueva/p.py", "a.log"] {
            std::fs::write(app.join(name), "x = 1\n").unwrap();
        }
        let folder = app.to_string_lossy().into_owned();
        let piñata = || vec!["app/piñata [1].py".to_owned()];
        run(&engine, &folder, GitActionDto::Stage { paths: piñata() });
        let status = engine.git_status(folder.clone());
        let paths = |files: &[GitFileChangeDto]| files.iter().map(|file| file.full_path.clone()).collect::<Vec<_>>();
        assert_eq!((status.availability, status.has_commits), (GitAvailabilityDto::Ready, false));
        assert_eq!(paths(&status.staged), [format!("{folder}/piñata [1].py")]);
        assert!(paths(&status.untracked).contains(&format!("{folder}/nueva/p.py")));
        assert_eq!(status.ignored, [format!("{folder}/a.log")]);

        run(&engine, &folder, GitActionDto::Unstage { paths: piñata() });
        assert!(engine.git_status(folder.clone()).staged.is_empty());
        run(&engine, &folder, GitActionDto::DeleteNew { paths: piñata() });
        assert!(!app.join("piñata [1].py").exists() && app.join("a.log").exists());
    }

    #[test]
    fn changes_travel_between_two_copies_through_a_server() {
        let dir = tempfile::tempdir().unwrap();
        let engine = ValCodeEngine::new().unwrap();
        let Some(mine) = repository(&engine, &dir.path().join("mio")) else { return };
        let server = dir.path().join("servidor.git").to_string_lossy().into_owned();
        engine.run_git(&mine, &["init", "-q", "--bare", "-b", "main", &server], QUICK_MS).unwrap();
        commit(&engine, &mine, "a.txt", "uno\n");

        assert_eq!(run(&engine, &mine, GitActionDto::Publish).kind, GitOutcomeKindDto::NeedsRemote);
        run(&engine, &mine, GitActionDto::AddRemote { url: server.clone() });
        assert_eq!(run(&engine, &mine, GitActionDto::Publish).kind, GitOutcomeKindDto::Done);
        assert_eq!(engine.git_status(mine.clone()).upstream, "origin/main");

        // La otra copia sube algo, y las dos avanzan a la vez.
        let parent = dir.path().to_string_lossy().into_owned();
        let other = run(&engine, &parent, GitActionDto::Clone { url: server }).folder.unwrap();
        for (name, value) in [("user.name", "Luis"), ("user.email", "luis@example.com")] {
            engine.run_git(&other, &["config", name, value], QUICK_MS).unwrap();
        }
        commit(&engine, &other, "b.txt", "dos\n");
        assert_eq!(run(&engine, &other, GitActionDto::Push).kind, GitOutcomeKindDto::Done);
        commit(&engine, &mine, "c.txt", "tres\n");
        let refused = run(&engine, &mine, GitActionDto::Push);
        assert!(refused.message.contains("Bájalos antes"), "{}", refused.message);
        let synced = run(&engine, &mine, GitActionDto::Sync);
        assert_eq!((synced.kind, synced.message.as_str()), (GitOutcomeKindDto::Done, "Cambios sincronizados"));
        assert!(Path::new(&mine).join("b.txt").exists());
        let status = engine.git_status(mine.clone());
        assert_eq!((status.ahead, status.behind), (0, 0));

        // La misma línea cambiada en los dos lados.
        run(&engine, &other, GitActionDto::Pull);
        commit(&engine, &other, "a.txt", "uno de Luis\n");
        run(&engine, &other, GitActionDto::Push);
        commit(&engine, &mine, "a.txt", "uno de Ana\n");
        assert_eq!(run(&engine, &mine, GitActionDto::Sync).kind, GitOutcomeKindDto::Conflicts);
        let conflict = engine.git_status(mine.clone()).unstaged[0].clone();
        assert_eq!(conflict.status_code, "U");
        // Una comparación abierta desde antes del conflicto recuerda el archivo como modificado.
        let remembered = GitFileChangeDto { status_code: "M".into(), ..conflict };
        let compared = engine.open_comparison(mine, crate::compare::CompareSourceDto::Unstaged { change: remembered }).unwrap();
        assert_eq!(compared.left_title, "a.txt (tu versión)");
        assert_eq!(compared.removed, 0);
    }

    #[test]
    fn branches_are_created_listed_and_switched() {
        let dir = tempfile::tempdir().unwrap();
        let engine = ValCodeEngine::new().unwrap();
        let Some(folder) = repository(&engine, &dir.path().join("web")) else { return };
        commit(&engine, &folder, "a.txt", "uno\n");
        let created = run(&engine, &folder, GitActionDto::CreateBranch { name: "mi rama".into() });
        assert_eq!(created.message, "Se creó la rama «mi-rama»");
        commit(&engine, &folder, "a.txt", "dos\n");
        let names: Vec<_> = engine.git_branches(folder.clone()).unwrap().into_iter().map(|b| (b.name, b.is_current)).collect();
        assert_eq!(names, [("mi-rama".to_owned(), true), ("main".to_owned(), false)]);

        // Con algo sin confirmar que se perdería, no se cambia.
        std::fs::write(Path::new(&folder).join("a.txt"), "tres\n").unwrap();
        let to_main = || GitActionDto::Switch { branch: "main".into(), is_remote: false };
        assert!(run(&engine, &folder, to_main()).message.contains("sin confirmar"));
        run(&engine, &folder, GitActionDto::Discard { paths: vec!["a.txt".into()] });
        assert_eq!(run(&engine, &folder, to_main()).kind, GitOutcomeKindDto::Done);
        assert_eq!(engine.git_status(folder).branch, "main");
    }

    #[test]
    fn a_branch_is_merged_and_a_half_done_merge_can_be_finished_or_undone() {
        let dir = tempfile::tempdir().unwrap();
        let engine = ValCodeEngine::new().unwrap();
        let Some(folder) = repository(&engine, &dir.path().join("web")) else { return };
        let read = |file: &str| std::fs::read_to_string(Path::new(&folder).join(file)).unwrap_or_default();
        let to = |branch: &str| run(&engine, &folder, GitActionDto::Switch { branch: branch.into(), is_remote: false });
        let merge = || run(&engine, &folder, GitActionDto::Merge { branch: "otra".into() });
        commit(&engine, &folder, "a.txt", "uno\n");
        run(&engine, &folder, GitActionDto::CreateBranch { name: "otra".into() });
        commit(&engine, &folder, "b.txt", "nuevo\n");
        to("main");
        assert_eq!(merge().message, "Se fusionó «otra»");
        assert_eq!(read("b.txt"), "nuevo\n");
        assert_eq!(merge().message, "Esta rama ya tiene todo lo de «otra»");
        assert_eq!(engine.git_status(folder.clone()).merge_message, None);

        // La misma línea en las dos ramas.
        to("otra");
        commit(&engine, &folder, "a.txt", "suyo\n");
        to("main");
        commit(&engine, &folder, "a.txt", "mío\n");
        assert_eq!(merge().kind, GitOutcomeKindDto::Conflicts);
        let status = engine.git_status(folder.clone());
        assert_eq!(status.merge_message.as_deref(), Some("Merge branch 'otra'"));
        assert_eq!(status.unstaged[0].status_code, "U");
        assert_eq!(run(&engine, &folder, GitActionDto::AbortMerge).kind, GitOutcomeKindDto::Done);
        assert_eq!((read("a.txt").as_str(), engine.git_status(folder.clone()).merge_message), ("mío\n", None));

        // Quedarse con lo propio no deja cambios, y aun así la fusión se confirma.
        merge();
        std::fs::write(Path::new(&folder).join("a.txt"), "mío\n").unwrap();
        run(&engine, &folder, GitActionDto::Stage { paths: vec!["a.txt".into()] });
        let status = engine.git_status(folder.clone());
        assert!(status.staged.is_empty() && status.unstaged.is_empty() && status.merge_message.is_some());
        let committed = run(&engine, &folder, GitActionDto::Commit { message: "Junta otra".into(), everything: true });
        assert_eq!(committed.kind, GitOutcomeKindDto::Done, "{}", committed.message);
        assert_eq!(merge().message, "Esta rama ya tiene todo lo de «otra»");
        assert_eq!(run(&engine, &folder, GitActionDto::Merge { branch: "--abort".into() }).kind, GitOutcomeKindDto::Failed);
    }

    #[test]
    fn a_plain_folder_says_it_has_no_repository() {
        let dir = tempfile::tempdir().unwrap();
        let folder = dir.path().to_string_lossy().into_owned();
        let status = ValCodeEngine::new().unwrap().git_status(folder);
        if status.availability == GitAvailabilityDto::NotInstalled {
            return;
        }
        assert_eq!(status.availability, GitAvailabilityDto::NoRepository);
        let nowhere = ValCodeEngine::new().unwrap().git_status("/no/existe".into());
        assert_eq!(nowhere.availability, GitAvailabilityDto::OutOfReach);
    }
}

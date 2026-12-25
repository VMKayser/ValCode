import * as vscode from 'vscode';
import { l10n, window } from 'vscode';

export const activate = () => window.setStatusBarMessage(l10n.t('{0} and {name}', 'x') + (vscode.window === window));

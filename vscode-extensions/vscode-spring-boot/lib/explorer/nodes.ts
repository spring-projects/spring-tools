import { TextDocumentShowOptions, ThemeColor, ThemeIcon, TreeItem, TreeItemCollapsibleState, Uri } from "vscode";
import { Location } from "vscode-languageclient";
import { LsStereoTypedNode } from "./structure-tree-manager";
import { describeBaseline } from "./baseline-labels";
import { StructureChange, structureDiffUri, structureProblemUri } from "./diff-decorations";
import * as ls from 'vscode-languageserver-protocol';

const CHANGE_ICON_COLORS: Record<StructureChange, string> = {
    added: "gitDecoration.addedResourceForeground",
    removed: "gitDecoration.deletedResourceForeground",
    modified: "gitDecoration.modifiedResourceForeground"
};

const CHANGE_TOOLTIPS: Record<StructureChange, string> = {
    added: "added since the captured baseline",
    removed: "removed since the captured baseline",
    modified: "changed since the captured baseline"
};

/**
 * The deepest changed nodes of the given trees, i.e. the changed nodes that have no changed child
 * of their own.
 *
 * Revealing exactly these is enough to make every changed node visible, since revealing a node
 * expands all of its ancestors. Nodes in branches without any change are left alone.
 */
export function deepestChangedNodes(nodes: StereotypedNode[]): StereotypedNode[] {
    const deepest: StereotypedNode[] = [];

    const visit = (node: StereotypedNode) => {
        let hasChangedChild = false;

        for (const child of node.children) {
            if (child.change) {
                hasChangedChild = true;
            }
            visit(child);
        }

        if (node.change && !hasChangedChild) {
            deepest.push(node);
        }
    };

    nodes.forEach(visit);
    return deepest;
}

/**
 * What a node for an element read from a JAR dependency carries instead of a location: the
 * element's JDT binding key, and the project whose classpath has the JAR - resolved into a
 * location by the language server only once the node is opened.
 */
export interface JavaElementReference {
    projectUri: string;
    bindingKey: string;
}

export const OPEN_JAVA_ELEMENT_CMD = "vscode-spring-boot.structure.openJavaElement";

export class StereotypedNode {

    private _hasBaseline?: boolean;

    constructor(private n: LsStereoTypedNode, public children: StereotypedNode[], protected parent?: StereotypedNode) {}
        
    getTreeItem(savedState?: TreeItemCollapsibleState, hideUnchanged = false, highlightChanges = true): TreeItem {
        const defaultState = savedState !== undefined ? savedState : TreeItemCollapsibleState.Collapsed;
        const visibleChildren = this.visibleChildren(hideUnchanged);
        const item = new TreeItem(this.label, visibleChildren.length ? defaultState : TreeItemCollapsibleState.None);
        item.iconPath = new ThemeIcon(this.n.attributes.icon);
        item.id = this.nodeId;

        // projects that include dependencies say how many
        const includedDependencies = this.projectId ? Number(this.n.attributes.includedDependencies) || 0 : 0;
        const descriptions: string[] = [];
        if (includedDependencies > 0) {
            descriptions.push(includedDependencies === 1 ? '1 dependency' : `${includedDependencies} dependencies`);
        }

        // projects whose Spring Modulith metadata is missing or outdated say why their tree is empty or
        // possibly not up to date
        const problem = this.projectId ? this.n.attributes.problem : undefined;
        if (problem) {
            descriptions.push(`\u26A0 ${problem.label}`);
        }
        if (descriptions.length) {
            item.description = descriptions.join(' \u00B7 ');
        }

        // nodes that changed since the captured baseline get their icon colored, and a colored
        // label plus a badge via the file decoration provider for the synthetic resource URI -
        // unless highlighting is turned off, in which case the tree looks entirely normal
        const change = highlightChanges ? this.change : undefined;
        if (change) {
            item.iconPath = new ThemeIcon(this.n.attributes.icon, new ThemeColor(CHANGE_ICON_COLORS[change]));
            item.resourceUri = structureDiffUri(change, this.nodeId);
        } else if (problem) {
            // no change to show: color the project's label as a warning (a description cannot be colored)
            item.resourceUri = structureProblemUri(this.nodeId);
        }

        // the tooltip combines the change status (any row can have one) with which baseline the
        // project as a whole is being compared against (project rows only) - built as lines rather
        // than a single string so either part can be present without the other
        const tooltipLines: string[] = [this.label];
        if (change) {
            // set explicitly whenever there's a change, otherwise the synthetic resource URI set
            // above shows up as the tooltip instead
            tooltipLines.push(`(${CHANGE_TOOLTIPS[change]})`);
        }
        // no baseline information at all (as opposed to "no baseline") when dependencies are
        // included - such a tree is never compared against one
        if (this.projectId && this.n.attributes.hasBaseline !== undefined) {
            tooltipLines.push(this.hasBaseline
                ? `Comparing against ${describeBaseline({
                    commitSha: this.comparedAgainstSha,
                    commitMessage: this.comparedAgainstMessage,
                    capturedAt: this.comparedAgainstCapturedAt
                })}`
                : 'No logical structure baseline captured yet');
        }
        if (problem) {
            tooltipLines.push(`\u26A0 ${problem.message}`);
        }
        if (tooltipLines.length > 1) {
            item.tooltip = tooltipLines.join(' ');
        }

        // a space separated list of markers, matched by the `when` clauses of the context menu
        // commands with `viewItem =~ /\bmarker\b/`, so that a node can carry several of them
        const markers: string[] = [];
        if (this.n.attributes.reference) {
            markers.push("stereotypedNodeWithReference");
        }
        if (this.projectId) {
            markers.push("project");
        }
        if (this.change && this.location) {
            // deliberately keyed off the actual change state rather than the highlighting toggle:
            // the changes are there to look at either way
            markers.push("changed");
        }
        if (markers.length) {
            item.contextValue = markers.join(" ");
        }

        const location = this.location;
        const javaElement = this.javaElement;
        if (location) {
            item.command = {
                command: "vscode.open",
                title: "Navigate",
                arguments: [Uri.parse(location.uri), {
                    selection: location.range
                } as TextDocumentShowOptions]
            };
        } else if (javaElement) {
            item.command = {
                command: OPEN_JAVA_ELEMENT_CMD,
                title: "Navigate",
                arguments: [javaElement, this.label]
            };
        }
        return item;
    }

    get projectId(): string {
        return this.n.attributes.projectId;
    }
    
    get nodeId(): string {
        return this.n.attributes.nodeId || this.n.attributes.text;
    }

    /**
     * The place in the source this node stands for, for the nodes that stand for one at all -
     * types, methods and the members below them, but not packages or stereotype groups.
     */
    get location(): Location | undefined {
        return this.n.attributes.location as Location;
    }

    /**
     * The element this node stands for when it has no location - one read from a JAR dependency,
     * opened in the class file editor of the Java tooling.
     */
    get javaElement(): JavaElementReference | undefined {
        return this.n.attributes.javaElement as JavaElementReference;
    }

    /**
     * How this node itself changed since the baseline captured for its project - only set for the
     * node a change actually happened to, never for the packages and groups above it, so that a
     * change highlights one row instead of the whole path leading to it.
     */
    get change(): StructureChange | undefined {
        const change = this.n.attributes.change;
        return change === "added" || change === "removed" || change === "modified" ? change : undefined;
    }

    /**
     * Whether this node changed, or anything below it did. This is what keeps the path to a change
     * visible while "hide unchanged nodes" is on, even though the containers along it are not
     * highlighted themselves.
     */
    get containsChanges(): boolean {
        return !!this.n.attributes.change;
    }

    /**
     * Whether a baseline was captured for this node's project, regardless of whether anything
     * actually changed since then. Only the root of a project's tree carries this attribute, so
     * nodes further down walk up to it.
     */
    get hasBaseline(): boolean {
        // walks up to the root, and every rendered row asks - the tree is rebuilt on every refresh,
        // so the answer is fixed for the life of this node
        if (this._hasBaseline === undefined) {
            this._hasBaseline = !!(this.parent ? this.parent.hasBaseline : this.n.attributes.hasBaseline);
        }
        return this._hasBaseline;
    }

    /**
     * The commit sha of the baseline this node's project tree was actually compared against - the
     * most recent one by default, or whichever one the user picked via "Select Baseline to Compare
     * Against". Only the root of a project's tree carries this attribute, so nodes further down
     * walk up to it, same as {@link hasBaseline}. `undefined` when there is no baseline at all.
     */
    get comparedAgainstSha(): string | undefined {
        return this.parent ? this.parent.comparedAgainstSha : this.n.attributes.comparedAgainstSha;
    }

    get comparedAgainstMessage(): string | undefined {
        return this.parent ? this.parent.comparedAgainstMessage : this.n.attributes.comparedAgainstMessage;
    }

    /**
     * When the baseline this node's project tree was compared against was captured. For a manually
     * captured snapshot this is the only thing identifying it, since it has no commit.
     */
    get comparedAgainstCapturedAt(): string | undefined {
        return this.parent ? this.parent.comparedAgainstCapturedAt : this.n.attributes.comparedAgainstCapturedAt;
    }

    /**
     * The children to show for this node.
     *
     * With `hideUnchanged` on and a baseline captured for this node's project, only the children
     * that changed are shown - which is exactly the path towards the changes, since a node
     * containing a change is reported as changed too. If nothing changed at all since the
     * baseline, this legitimately hides every child. Projects without a captured baseline are
     * never filtered, otherwise their whole tree would look empty.
     */
    visibleChildren(hideUnchanged: boolean): StereotypedNode[] {
        if (!hideUnchanged || !this.hasBaseline) {
            return this.children;
        }
        return this.children.filter(child => child.containsChanges);
    }
    
    get label(): string {
        return this.n.attributes.text || '';
    }

    get referenceValue(): ls.Location | undefined {
        return this.n.attributes.reference as ls.Location;
    }

    getParent(): StereotypedNode | undefined {
        return this.parent;
    }

}

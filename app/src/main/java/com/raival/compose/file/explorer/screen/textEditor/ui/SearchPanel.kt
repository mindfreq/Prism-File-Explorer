package com.raival.compose.file.explorer.screen.textEditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.raival.compose.file.explorer.R
import com.raival.compose.file.explorer.common.ui.CheckableText
import com.raival.compose.file.explorer.common.ui.Space
import com.raival.compose.file.explorer.screen.textEditor.model.SearchRegex
import com.raival.compose.file.explorer.screen.textEditor.model.Searcher
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.EditorSearcher

@Composable
fun SearchPanel(
    codeEditor: CodeEditor,
    searcher: Searcher
) {
    fun codeEditorSearcher() = codeEditor.searcher
    fun hasQuery() =
        SearchRegex.canSearch(searcher.query, searcher.useRegex) &&
            codeEditorSearcher().matchedPositionCount > 0

    // The editor compiles regex queries itself and throws
    // PatternSyntaxException on an unfinished pattern such as "(" typed
    // character by character, which used to crash the viewer/editor.
    // Validate first; an invalid pattern simply shows no matches.
    fun runSearch() {
        if (searcher.query.isEmpty()) {
            searcher.regexInvalid = false
            codeEditor.searcher.stopSearch()
            codeEditor.invalidate()
        } else if (SearchRegex.canSearch(searcher.query, searcher.useRegex)) {
            searcher.regexInvalid = false
            codeEditor.searcher.search(
                searcher.query,
                EditorSearcher.SearchOptions(!searcher.caseSensitive, searcher.useRegex)
            )
        } else {
            searcher.regexInvalid = true
            codeEditor.searcher.stopSearch()
            codeEditor.invalidate()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colorScheme.surfaceContainer)
            .padding(8.dp)
    ) {
        LaunchedEffect(Unit) { runSearch() }

        TextField(
            modifier = Modifier.fillMaxWidth(),
            value = searcher.query,
            onValueChange = {
                searcher.query = it
                runSearch()
            },
            label = { Text(text = stringResource(R.string.find)) },
            isError = searcher.regexInvalid,
            supportingText = if (searcher.regexInvalid) {
                // No dedicated string resource yet; coordinator to localize.
                { Text(text = "Invalid regular expression") }
            } else {
                null
            },
        )

        Space(size = 4.dp)

        TextField(
            modifier = Modifier.fillMaxWidth(),
            value = searcher.replace,
            onValueChange = { searcher.replace = it },
            label = { Text(text = stringResource(R.string.replace)) },
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.Center
        ) {
            CheckableText(
                modifier = Modifier
                    .weight(1f)
                    .padding(12.dp),
                checked = searcher.useRegex,
                onCheckedChange = {
                    searcher.useRegex = it
                    runSearch()
                },
                uncheckedBoxBackgroundColor = colorScheme.surfaceColorAtElevation(8.dp),
                text = { Text(text = stringResource(R.string.regex)) }
            )

            CheckableText(
                modifier = Modifier
                    .weight(1f)
                    .padding(12.dp),
                checked = searcher.caseSensitive,
                onCheckedChange = {
                    searcher.caseSensitive = it
                    runSearch()
                },
                uncheckedBoxBackgroundColor = colorScheme.surfaceColorAtElevation(8.dp),
                text = { Text(text = stringResource(R.string.case_sensitive)) }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth()
        ) {
            Space(size = 8.dp)
            OutlinedButton(
                onClick = {
                    if (hasQuery()) runCatching { codeEditorSearcher().replaceCurrentMatch(searcher.replace) }
                }
            ) {
                Text(text = stringResource(R.string.rep))
            }
            Space(size = 8.dp)
            OutlinedButton(
                onClick = {
                    if (hasQuery()) runCatching { codeEditorSearcher().replaceAll(searcher.replace) }
                }
            ) {
                Text(text = stringResource(R.string.all))
            }
            Space(size = 8.dp)
            OutlinedButton(
                modifier = Modifier.weight(1f),
                onClick = {
                    if (hasQuery()) codeEditorSearcher().gotoPrevious()
                }
            ) {
                Text(text = stringResource(R.string.prev))
            }
            Space(size = 8.dp)
            OutlinedButton(
                modifier = Modifier.weight(1f),
                onClick = {
                    if (hasQuery()) codeEditorSearcher().gotoNext()
                }
            ) {
                Text(text = stringResource(R.string.next))
            }
            Space(size = 8.dp)
        }
    }
}
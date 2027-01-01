package app.hearth.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.TheaterComedy
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import app.hearth.R
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.Persona
import app.hearth.domain.PersonaId

// The persona of a chat as the screen shows it: the rows of the plus menu that choose one before the chat begins,
// and the line under the top bar that names the one a chat was given.

/** The symbol that stands for a persona, wherever one is shown. */
internal val PersonaIcon: ImageVector = Icons.Outlined.TheaterComedy

/** The personas the plus menu offers, and what choosing one does. */
internal class PersonaChoices(
    val personas: List<Persona>,
    /** The name of the one the chat has, if it has one. */
    val chosenName: String?,
    val isChosen: (Persona) -> Boolean,
    /** Gives the chat the persona, or none with `null`. */
    val onChoose: (PersonaId?) -> Unit,
)

/** What the plus menu offers for the chat's persona; `null` where none can be chosen. */
internal fun personaChoices(viewModel: ChatViewModel, personas: List<Persona>, onChoose: (PersonaId?) -> Unit): PersonaChoices? {
    if (!viewModel.offersPersonas(personas)) return null
    return PersonaChoices(personas, viewModel.conversation.persona?.name, viewModel::isChosen, onChoose)
}

/** The rows that choose the chat's persona: none, then each that is saved, the one chosen marked with a tick. */
@Composable
internal fun PersonaMenuRows(choices: PersonaChoices, onDismiss: () -> Unit) {
    val choose: (PersonaId?) -> Unit = { id ->
        onDismiss()
        choices.onChoose(id)
    }
    PersonaMenuRow(stringResource(R.string.personas_none), isChosen = choices.chosenName == null) { choose(null) }
    choices.personas.forEach { persona -> PersonaMenuRow(persona.name, choices.isChosen(persona)) { choose(persona.id) } }
}

@Composable
private fun PersonaMenuRow(name: String, isChosen: Boolean, onClick: () -> Unit) {
    val iconSize = Modifier.size(HearthTheme.sizes.iconM)
    DropdownMenuItem(
        text = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        onClick = onClick,
        modifier = Modifier.semantics { selected = isChosen },
        trailingIcon = if (isChosen) ({ Icon(Icons.Outlined.Check, contentDescription = null, modifier = iconSize) }) else null,
        colors = MenuDefaults.itemColors(textColor = HearthTheme.colors.ink, trailingIconColor = HearthTheme.colors.pine),
    )
}

/** The name of the persona the chat was given, under the top bar, so that it is plain what role the replies take. */
@Composable
internal fun PersonaMark(name: String) {
    val colors = HearthTheme.colors
    val spacing = HearthTheme.spacing
    val label = stringResource(R.string.personas_chat_mark, name)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = spacing.xxxl, end = spacing.xxxl, bottom = spacing.xs)
            .clearAndSetSemantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.xs, Alignment.CenterHorizontally),
    ) {
        Icon(PersonaIcon, null, tint = colors.mute, modifier = Modifier.size(HearthTheme.sizes.iconXs))
        Text(name, color = colors.mute, style = HearthTheme.type.caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

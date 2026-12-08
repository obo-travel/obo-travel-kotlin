// A short Android sample, not built by this repository. See README.md here.
package com.example.oboweekends

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.onebookingonline.obotravel.OboTravelClient
import com.onebookingonline.obotravel.OboTravelConfig
import com.onebookingonline.obotravel.OboTravelException
import com.onebookingonline.obotravel.Weekend
import kotlinx.coroutines.launch

class WeekendsActivity : ComponentActivity() {
    // One client for the activity. No personal key: a key inside an app can be
    // read by anyone who has the app.
    private val client = OboTravelClient(OboTravelConfig(sourceContext = "android-sample"))
    private val weekends = mutableStateOf<List<Weekend>>(emptyList())
    private val status = mutableStateOf("Loading...")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Column(Modifier.padding(16.dp)) {
                    Text(status.value, style = MaterialTheme.typography.titleMedium)
                    LazyColumn {
                        items(weekends.value) { weekend -> WeekendRow(weekend) }
                    }
                }
            }
        }
        // The client runs its request on Dispatchers.IO; the call is cancelled
        // with the activity. One call, no retry.
        lifecycleScope.launch {
            try {
                val found = client.findCheapestWeekends(destination = "Lisbon", weeks = 8)
                weekends.value = found.weekends
                // Indicative totals from tracked prices: the search page shows live prices.
                status.value = "Weekends in ${found.destination ?: "Lisbon"} (indicative)"
            } catch (e: OboTravelException) {
                status.value = if (e.retryable) "Busy right now, try again later." else "Could not load: ${e.code}"
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun WeekendRow(weekend: Weekend) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable { weekend.searchUrl?.let(::openLink) }
                .padding(vertical = 12.dp),
        ) {
            Text("${weekend.checkIn} to ${weekend.checkOut}")
            Text(weekend.price?.text().orEmpty(), style = MaterialTheme.typography.bodyLarge)
        }
    }

    // The link is opened exactly as received.
    private fun openLink(url: String) {
        CustomTabsIntent.Builder().build().launchUrl(this, Uri.parse(url))
    }
}

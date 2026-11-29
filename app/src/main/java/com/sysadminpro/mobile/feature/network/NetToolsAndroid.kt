package com.sysadminpro.mobile.feature.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.NetworkInterface

fun NetTools.localInfo(context: Context): LocalNetInfo {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        val lp = net?.let { cm.getLinkProperties(it) }
        val transport = when {
            caps == null -> "Offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            else -> "Other"
        }
        val ifaces = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp && !it.isLoopback }.map { ni ->
                ni.name + ": " + ni.interfaceAddresses.joinToString(", ") { "${it.address.hostAddress?.substringBefore('%')}/${it.networkPrefixLength}" }
            }
        } catch (_: Exception) { emptyList() }
        return LocalNetInfo(
            transport, lp?.interfaceName,
            lp?.linkAddresses?.map { it.toString() } ?: emptyList(),
            lp?.routes?.filter { it.isDefaultRoute }?.mapNotNull { it.gateway?.hostAddress } ?: emptyList(),
            lp?.dnsServers?.mapNotNull { it.hostAddress } ?: emptyList(),
            ifaces,
        )
    }

fun NetTools.systemDns(context: Context): List<String> = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.activeNetwork?.let { cm.getLinkProperties(it) }?.dnsServers?.mapNotNull { it.hostAddress } ?: emptyList()
    } catch (_: Exception) { emptyList() }

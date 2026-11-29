#!/usr/bin/env python3
"""
Attacker IP Dashboard TUI
Displays real-time attacker IP information including:
- Proxy IP (what the server sees)
- Real IP (discovered via X-Forwarded-For, WebRTC leaks)
- Classification (hacker/user/service/unknown)
- Detection methods used
- Geolocation and threat intelligence
"""

import curses
import json
import os
import sys
import time
import socket
import subprocess
from collections import deque
from datetime import datetime
from pathlib import Path
import threading
import requests

# Configuration
DEFENDER_DIR = Path(__file__).parent
LOG_DIR = DEFENDER_DIR / "logs"
RECON_DIR = LOG_DIR / "attacker_recon"
ALERTS_LOG = LOG_DIR / "alerts.log"
DEFENDER_LOG = LOG_DIR / "defender.log"
C2_HOST = '127.0.0.1'
C2_PORT = 4444
REFRESH_MS = 3000  # Refresh every 3 seconds

class AttackerDashboard:
    def __init__(self):
        self.attackers = {}  # ip -> attacker data
        self.selected_attacker = None
        self.refresh_timer = 0
        self.refresh_interval = REFRESH_MS / 1000
        self.running = True
        self.scroll_offset = 0
        self.max_display = 0
        self.view_mode = 'list'  # 'list' or 'detail'
        self.sort_by = 'lastSeen'  # 'lastSeen', 'classification', 'realIP', 'threat'
        self.sort_reverse = True
        
        # Color pairs
        self.COLOR_HACKER = 1
        self.COLOR_USER = 2
        self.COLOR_SERVICE = 3
        self.COLOR_UNKNOWN = 4
        self.COLOR_REAL_IP = 5
        self.COLOR_PROXY = 6
        self.COLOR_HEADER = 7
        self.COLOR_SELECTED = 8
        self.COLOR_WARNING = 9
        
        # Start background data fetcher
        self.data_thread = threading.Thread(target=self.background_fetch, daemon=True)
        self.data_thread.start()
        
        # Initial fetch
        self.fetch_data()
    
    def background_fetch(self):
        """Background thread to fetch data periodically"""
        while self.running:
            time.sleep(self.refresh_interval)
            if self.running:
                self.fetch_data()
    
    def fetch_data(self):
        """Fetch attacker data from multiple sources"""
        try:
            # 1. Get IP classifications from defender log
            self.parse_defender_log()
            
            # 2. Get attacker recon data
            self.parse_recon_data()
            
            # 3. Get alerts
            self.parse_alerts()
            
        except Exception as e:
            pass  # Silently handle errors in background thread
    
    def parse_defender_log(self):
        """Parse defender.log for IP-LOG entries with real IP info"""
        if not DEFENDER_LOG.exists():
            return
            
        try:
            with open(DEFENDER_LOG, 'r') as f:
                lines = f.readlines()[-500:]  # Last 500 lines
                
            for line in lines:
                if '[IP-LOG]' in line:
                    self.parse_ip_log_line(line)
        except Exception:
            pass
    
    def parse_ip_log_line(self, line):
        """Parse a single IP-LOG line"""
        # Format: [IP-LOG] HACKER   1.2.3.4 -> port 8443 (api) [attack:sql]
        # With real IP: [REAL IP] 5.6.7.8 (via X-Forwarded-For)
        try:
            parts = line.strip().split()
            if len(parts) < 6:
                return
                
            classification = parts[1].strip()
            ip = parts[2].strip()
            
            # Extract port and service
            port = None
            service = None
            for i, part in enumerate(parts):
                if part == 'port' and i + 1 < len(parts):
                    port = parts[i + 1].rstrip(',(')
                if part.startswith('(') and part.endswith(')'):
                    service = part[1:-1]
            
            # Extract real IP from subsequent lines (we'd need to track multi-line)
            # For now, we'll rely on recon data for real IPs
            
            if ip not in self.attackers:
                self.attackers[ip] = {
                    'ip': ip,
                    'classification': classification.lower(),
                    'firstSeen': datetime.now().isoformat(),
                    'lastSeen': datetime.now().isoformat(),
                    'ports': set(),
                    'services': set(),
                    'realIPs': set(),
                    'proxyIP': None,
                    'detectionMethods': set(),
                    'threatScore': 0,
                    'geolocation': {},
                    'recon': {}
                }
            
            attacker = self.attackers[ip]
            attacker['lastSeen'] = datetime.now().isoformat()
            if port:
                attacker['ports'].add(int(port))
            if service:
                attacker['services'].add(service)
                
        except Exception:
            pass
    
    def parse_recon_data(self):
        """Parse attacker recon JSON files"""
        if not RECON_DIR.exists():
            return
            
        try:
            for recon_file in RECON_DIR.glob('*.json'):
                try:
                    with open(recon_file, 'r') as f:
                        data = json.load(f)
                    
                    ip = data.get('ip')
                    if not ip:
                        continue
                    
                    if ip not in self.attackers:
                        self.attackers[ip] = {
                            'ip': ip,
                            'classification': 'unknown',
                            'firstSeen': datetime.now().isoformat(),
                            'lastSeen': datetime.now().isoformat(),
                            'ports': set(),
                            'services': set(),
                            'realIPs': set(),
                            'proxyIP': None,
                            'detectionMethods': set(),
                            'threatScore': 0,
                            'geolocation': {},
                            'recon': {}
                        }
                    
                    attacker = self.attackers[ip]
                    attacker['recon'] = data
                    attacker['lastSeen'] = datetime.now().isoformat()
                    
                    # Extract real IPs from recon
                    if data.get('geolocation'):
                        geo = data['geolocation']
                        attacker['geolocation'] = {
                            'country': geo.get('country', 'Unknown'),
                            'city': geo.get('city', 'Unknown'),
                            'org': geo.get('org', 'Unknown'),
                            'asn': geo.get('asn', 'Unknown')
                        }
                    
                    if data.get('vpn_detection'):
                        vpn = data['vpn_detection']
                        attacker['proxyIP'] = ip
                        if vpn.get('is_vpn') or vpn.get('is_proxy') or vpn.get('is_tor'):
                            attacker['detectionMethods'].add('vpn_proxy_detection')
                    
                    if data.get('os_hints'):
                        attacker['os'] = data['os_hints'].get('likely_os', 'Unknown')
                    
                    if data.get('threats'):
                        attacker['threatScore'] = data['threats'].get('score', 0)
                    
                    # Check for WebRTC leak data in summary
                    summary = data.get('summary', '')
                    if 'PUBLIC (WAN)' in summary or 'webrtc' in summary.lower():
                        attacker['detectionMethods'].add('webrtc')
                    
                except Exception:
                    continue
                    
        except Exception:
            pass
    
    def parse_alerts(self):
        """Parse alerts.log for additional threat info"""
        if not ALERTS_LOG.exists():
            return
            
        try:
            with open(ALERTS_LOG, 'r') as f:
                lines = f.readlines()[-100:]
                
            for line in lines:
                try:
                    alert = json.loads(line.strip())
                    # Extract IP from alert message
                    msg = alert.get('message', '')
                    # Try to find IP in message
                    import re
                    ips = re.findall(r'\b(?:\d{1,3}\.){3}\d{1,3}\b', msg)
                    for ip in ips:
                        if ip in self.attackers:
                            self.attackers[ip]['lastSeen'] = alert.get('timestamp', datetime.now().isoformat())
                            if alert.get('type') == 'IP_BLOCKED':
                                self.attackers[ip]['blocked'] = True
                            if 'attack' in alert.get('type', '').lower():
                                self.attackers[ip]['threatScore'] = min(100, self.attackers[ip].get('threatScore', 0) + 10)
                except Exception:
                    continue
        except Exception:
            pass
    
    def get_sorted_attackers(self):
        """Get attackers sorted by current sort criteria"""
        attackers_list = list(self.attackers.values())
        
        def sort_key(a):
            if self.sort_by == 'lastSeen':
                return a.get('lastSeen', '')
            elif self.sort_by == 'classification':
                return a.get('classification', '')
            elif self.sort_by == 'realIP':
                return len(a.get('realIPs', []))
            elif self.sort_by == 'threat':
                return a.get('threatScore', 0)
            return a.get('lastSeen', '')
        
        attackers_list.sort(key=sort_key, reverse=self.sort_reverse)
        return attackers_list
    
    def get_classification_color(self, classification):
        """Get curses color pair for classification"""
        colors = {
            'hacker': self.COLOR_HACKER,
            'user': self.COLOR_USER,
            'service': self.COLOR_SERVICE,
            'unknown': self.COLOR_UNKNOWN
        }
        return colors.get(classification.lower(), self.COLOR_UNKNOWN)
    
    def draw_header(self, win):
        """Draw header with title and stats"""
        max_y, max_x = win.getmaxyx()
        win.clear()
        
        # Title
        title = " ATTACKER IP DASHBOARD - Real IP Detection "
        win.addstr(0, (max_x - len(title)) // 2, title, curses.A_BOLD | curses.color_pair(self.COLOR_HEADER))
        
        # Stats
        total = len(self.attackers)
        hackers = sum(1 for a in self.attackers.values() if a.get('classification') == 'hacker')
        with_real_ip = sum(1 for a in self.attackers.values() if a.get('realIPs'))
        blocked = sum(1 for a in self.attackers.values() if a.get('blocked'))
        
        stats = f" Total: {total} | Hackers: {hackers} | Real IPs Found: {with_real_ip} | Blocked: {blocked} "
        win.addstr(1, (max_x - len(stats)) // 2, stats, curses.color_pair(self.COLOR_HEADER))
        
        # Sort indicator
        sort_indicators = {
            'lastSeen': 'Last Seen',
            'classification': 'Classification',
            'realIP': 'Real IP Count',
            'threat': 'Threat Score'
        }
        sort_info = f" Sort: {sort_indicators.get(self.sort_by, 'Last Seen')} ({'DESC' if self.sort_reverse else 'ASC'}) | View: {self.view_mode.upper()} | app 8443,3001-3005,8080,9080 | honeypot ports scoped; game/voice never filtered | s:Sort v:View q:Quit "
        win.addstr(2, 0, sort_info[:max_x-1], curses.A_DIM)
        
        return 3  # Return y offset for content
    
    def draw_attacker_list(self, win, start_y):
        """Draw the attacker list"""
        max_y, max_x = win.getmaxyx()
        content_height = max_y - start_y - 1  # Leave room for footer
        
        attackers = self.get_sorted_attackers()
        self.max_display = min(len(attackers), content_height)
        
        # Draw headers
        header = f"{'#':<4} {'IP':<15} {'Classification':<12} {'Real IP(s)':<20} {'Proxy IP':<15} {'Methods':<15} {'Threat':<6} {'Geo':<15}"
        win.addstr(start_y, 0, header[:max_x-1], curses.A_BOLD | curses.A_UNDERLINE)
        
        # Draw attackers
        for i in range(self.max_display):
            idx = self.scroll_offset + i
            if idx >= len(attackers):
                break
                
            attacker = attackers[idx]
            y = start_y + 1 + i
            
            # Selection highlight
            is_selected = (self.selected_attacker == attacker['ip'])
            attr = curses.A_REVERSE if is_selected else 0
            
            # Classification color
            cls_color = self.get_classification_color(attacker.get('classification', 'unknown'))
            
            # Format fields
            num = f"{idx+1:<4}"
            ip = f"{attacker['ip']:<15}"
            cls = f"{attacker['classification'].upper():<12}"
            
            real_ips = list(attacker.get('realIPs', []))
            real_ip_str = ', '.join(real_ips[:2]) if real_ips else 'None'
            if len(real_ips) > 2:
                real_ip_str += f' +{len(real_ips)-2}'
            real_ip_display = f"{real_ip_str:<20}"
            
            proxy_ip = attacker.get('proxyIP', 'Direct')[:14]
            proxy_display = f"{proxy_ip:<15}"
            
            methods = ', '.join(list(attacker.get('detectionMethods', []))[:2])
            if len(attacker.get('detectionMethods', [])) > 2:
                methods += '+'
            methods_display = f"{methods:<15}"
            
            threat = f"{attacker.get('threatScore', 0):<6}"
            
            geo = attacker.get('geolocation', {})
            geo_str = f"{geo.get('country', '??')} {geo.get('city', '')}"[:14]
            geo_display = f"{geo_str:<15}"
            
            line = f"{num} {ip} {cls} {real_ip_display} {proxy_display} {methods_display} {threat} {geo_display}"
            
            # Apply color to classification field
            try:
                win.addstr(y, 0, line[:max_x-1], attr)
                # Override classification with color
                cls_start = len(num) + len(ip) + 1
                win.addstr(y, cls_start, cls[:12], attr | curses.color_pair(cls_color))
                # Color real IPs red if found
                if real_ips:
                    real_start = cls_start + 12 + 1
                    win.addstr(y, real_start, real_ip_display[:20], attr | curses.color_pair(self.COLOR_REAL_IP))
            except curses.error:
                pass
        
        # Footer
        footer_y = max_y - 1
        footer = " ↑/↓: Navigate | Enter: Detail | s: Sort | v: View | r: Refresh | q: Quit "
        win.addstr(footer_y, 0, footer[:max_x-1], curses.A_DIM)
    
    def draw_detail_view(self, win, start_y):
        """Draw detailed view of selected attacker"""
        if not self.selected_attacker or self.selected_attacker not in self.attackers:
            self.view_mode = 'list'
            return
            
        attacker = self.attackers[self.selected_attacker]
        max_y, max_x = win.getmaxyx()
        
        y = start_y
        
        # Title
        title = f" DETAILED VIEW: {attacker['ip']} "
        win.addstr(y, 0, title, curses.A_BOLD | curses.color_pair(self.COLOR_HEADER))
        y += 1
        
        # Classification
        cls = attacker.get('classification', 'unknown').upper()
        cls_color = self.get_classification_color(attacker.get('classification', 'unknown'))
        win.addstr(y, 0, f"Classification: ", curses.A_BOLD)
        win.addstr(y, 16, cls, curses.color_pair(cls_color))
        y += 1
        
        # Real IPs
        real_ips = list(attacker.get('realIPs', []))
        if real_ips:
            win.addstr(y, 0, "REAL IP(s) DISCOVERED:", curses.A_BOLD | curses.color_pair(self.COLOR_REAL_IP))
            y += 1
            for rip in real_ips:
                win.addstr(y, 2, f"→ {rip}", curses.color_pair(self.COLOR_REAL_IP))
                y += 1
        else:
            win.addstr(y, 0, "Real IP(s): Not discovered yet", curses.A_DIM)
            y += 1
        
        # Proxy IP
        if attacker.get('proxyIP'):
            win.addstr(y, 0, f"Proxy IP: {attacker['proxyIP']}", curses.color_pair(self.COLOR_PROXY))
            y += 1
        
        # Detection Methods
        methods = attacker.get('detectionMethods', [])
        if methods:
            win.addstr(y, 0, "Detection Methods:", curses.A_BOLD)
            y += 1
            for m in methods:
                win.addstr(y, 2, f"• {m}", curses.A_NORMAL)
                y += 1
        y += 1
        
        # Geolocation
        geo = attacker.get('geolocation', {})
        if geo:
            win.addstr(y, 0, "Geolocation:", curses.A_BOLD)
            y += 1
            win.addstr(y, 2, f"Country: {geo.get('country', 'Unknown')}")
            y += 1
            win.addstr(y, 2, f"City: {geo.get('city', 'Unknown')}")
            y += 1
            win.addstr(y, 2, f"ISP/Org: {geo.get('org', 'Unknown')}")
            y += 1
            win.addstr(y, 2, f"ASN: {geo.get('asn', 'Unknown')}")
            y += 2
        
        # Threat Score
        threat = attacker.get('threatScore', 0)
        threat_color = self.COLOR_HACKER if threat >= 60 else self.COLOR_WARNING if threat >= 30 else self.COLOR_USER
        win.addstr(y, 0, f"Threat Score: {threat}/100", curses.A_BOLD | curses.color_pair(threat_color))
        y += 1
        
        # Recon data
        recon = attacker.get('recon', {})
        if recon:
            win.addstr(y, 0, "Reconnaissance Data:", curses.A_BOLD)
            y += 1
            if recon.get('os_hints'):
                os_info = recon['os_hints']
                win.addstr(y, 2, f"OS: {os_info.get('likely_os', 'Unknown')} ({os_info.get('confidence', 0)}%)")
                y += 1
            if recon.get('ports'):
                open_ports = [f"{p['port']}({p.get('service', '?')})" for p in recon['ports'][:10]]
                win.addstr(y, 2, f"Open Ports: {', '.join(open_ports)}")
                y += 1
            if recon.get('vpn_detection'):
                vpn = recon['vpn_detection']
                win.addstr(y, 2, f"VPN/Proxy: {'YES' if vpn.get('is_vpn') else 'NO'} | Tor: {'YES' if vpn.get('is_tor') else 'NO'} | Hosting: {'YES' if vpn.get('is_hosting') else 'NO'}")
                y += 1
            if recon.get('summary'):
                win.addstr(y, 2, f"Summary: {recon['summary'][:max_x-4]}")
                y += 1
        
        # Connection info
        win.addstr(y, 0, "Connections:", curses.A_BOLD)
        y += 1
        for port in sorted(attacker.get('ports', [])):
            win.addstr(y, 2, f"Port {port}")
            y += 1
        for svc in sorted(attacker.get('services', [])):
            win.addstr(y, 2, f"Service: {svc}")
            y += 1
        
        # Footer
        footer_y = max_y - 1
        footer = " b: Back | q: Quit "
        win.addstr(footer_y, 0, footer, curses.A_DIM)
    
    def handle_keypress(self, key):
        """Handle keyboard input"""
        attackers = self.get_sorted_attackers()
        
        if key in (ord('q'), ord('Q'), 27):  # Quit
            self.running = False
            return
        
        if self.view_mode == 'list':
            if key == curses.KEY_UP:
                if self.selected_attacker:
                    idx = next((i for i, a in enumerate(attackers) if a['ip'] == self.selected_attacker), 0)
                    if idx > 0:
                        self.selected_attacker = attackers[idx-1]['ip']
                        if idx - 1 < self.scroll_offset:
                            self.scroll_offset = idx - 1
                elif attackers:
                    self.selected_attacker = attackers[0]['ip']
                    
            elif key == curses.KEY_DOWN:
                if self.selected_attacker:
                    idx = next((i for i, a in enumerate(attackers) if a['ip'] == self.selected_attacker), -1)
                    if idx + 1 < len(attackers):
                        self.selected_attacker = attackers[idx+1]['ip']
                        if idx + 1 >= self.scroll_offset + self.max_display:
                            self.scroll_offset = idx + 1 - self.max_display + 1
                elif attackers:
                    self.selected_attacker = attackers[0]['ip']
                    
            elif key == curses.KEY_ENTER or key == 10:  # Enter - detail view
                if self.selected_attacker:
                    self.view_mode = 'detail'
                    
            elif key == ord('s'):  # Sort
                sort_options = ['lastSeen', 'classification', 'realIP', 'threat']
                current_idx = sort_options.index(self.sort_by)
                self.sort_by = sort_options[(current_idx + 1) % len(sort_options)]
                self.scroll_offset = 0
                
            elif key == ord('S'):  # Shift+S - reverse sort
                self.sort_reverse = not self.sort_reverse
                
            elif key == ord('v'):  # View mode toggle
                pass  # Already in list view
                
            elif key == ord('r'):  # Refresh
                self.fetch_data()
                self.scroll_offset = 0
                
        elif self.view_mode == 'detail':
            if key in (ord('b'), ord('B'), 27):  # Back
                self.view_mode = 'list'
            elif key == ord('q'):
                self.running = False
    
    def run(self, stdscr):
        """Main TUI loop"""
        curses.curs_set(0)
        curses.start_color()
        curses.use_default_colors()
        
        # Initialize color pairs
        curses.init_pair(self.COLOR_HACKER, curses.COLOR_RED, -1)
        curses.init_pair(self.COLOR_USER, curses.COLOR_GREEN, -1)
        curses.init_pair(self.COLOR_SERVICE, curses.COLOR_BLUE, -1)
        curses.init_pair(self.COLOR_UNKNOWN, curses.COLOR_YELLOW, -1)
        curses.init_pair(self.COLOR_REAL_IP, curses.COLOR_RED, -1)
        curses.init_pair(self.COLOR_PROXY, curses.COLOR_CYAN, -1)
        curses.init_pair(self.COLOR_HEADER, curses.COLOR_WHITE, curses.COLOR_BLUE)
        curses.init_pair(self.COLOR_SELECTED, curses.COLOR_BLACK, curses.COLOR_WHITE)
        curses.init_pair(self.COLOR_WARNING, curses.COLOR_MAGENTA, -1)
        
        # Initial data fetch
        self.fetch_data()
        
        while self.running:
            stdscr.clear()
            max_y, max_x = stdscr.getmaxyx()
            
            # Draw header
            content_start = self.draw_header(stdscr)
            
            # Draw content based on view mode
            if self.view_mode == 'list':
                self.draw_attacker_list(stdscr, content_start)
            else:
                self.draw_detail_view(stdscr, content_start)
            
            stdscr.refresh()
            
            # Handle input with timeout
            stdscr.timeout(100)
            key = stdscr.getch()
            if key != -1:
                self.handle_keypress(key)
            
            # Check if background fetch updated data
            time.sleep(0.05)

def main():
    dashboard = AttackerDashboard()
    try:
        curses.wrapper(dashboard.run)
    except KeyboardInterrupt:
        pass

if __name__ == "__main__":
    main()
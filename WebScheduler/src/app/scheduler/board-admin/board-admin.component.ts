import { Component, ElementRef, HostListener, OnInit, ViewChild } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { IAdminUser } from 'src/app/_models/AdminUser';
import { AdminService } from 'src/app/_services/admin.service';
import { TokenStorageService } from 'src/app/_services/token-storage.service';

@Component({
    selector: 'app-board-admin',
    templateUrl: './board-admin.component.html',
    styleUrls: ['./board-admin.component.css'],
    standalone: false
})
export class BoardAdminComponent implements OnInit {

  currentUsername = '';

  users: IAdminUser[] = [];
  loading = false;

  // Realtime search
  searchText = '';
  filteredUsers: IAdminUser[] = [];
  showDropdown = false;

  // Selected user management
  selectedUser: IAdminUser | null = null;
  newPassword = '';
  savingAdmin = false;
  savingPassword = false;

  // Inline feedback on the management panel
  message = '';
  messageError = false;

  // Current-admins list state
  removingUsername: string | null = null;
  adminsError = '';

  @ViewChild('searchBox') searchBox?: ElementRef<HTMLElement>;

  constructor(
    private adminService: AdminService,
    private tokenStorageService: TokenStorageService,
    private translate: TranslateService
  ) { }

  ngOnInit(): void {
    this.currentUsername = this.tokenStorageService.getUser()?.username ?? '';
    this.loadUsers();
  }

  /** Admins shown in the "current administrators" list. */
  get admins(): IAdminUser[] {
    return this.users.filter(u => u.admin);
  }

  loadUsers(): void {
    this.loading = true;
    this.adminService.getUsers().subscribe({
      next: (data) => {
        this.users = data;
        this.loading = false;
        this.applyFilter();
        this.syncSelectedUser();
      },
      error: () => { this.users = []; this.loading = false; }
    });
  }

  // ── Search ──────────────────────────────────────────────
  onSearch(): void {
    this.applyFilter();
    this.showDropdown = this.searchText.trim().length > 0;
  }

  private applyFilter(): void {
    const search = this.searchText.trim().toLowerCase();
    this.filteredUsers = search
      ? this.users.filter(u =>
          u.username.toLowerCase().includes(search) ||
          (u.email ?? '').toLowerCase().includes(search))
      : [];
  }

  selectUser(user: IAdminUser): void {
    this.selectedUser = user;
    this.searchText = user.username;
    this.showDropdown = false;
    this.newPassword = '';
    this.message = '';
    this.messageError = false;
  }

  clearSearch(): void {
    this.selectedUser = null;
    this.searchText = '';
    this.filteredUsers = [];
    this.showDropdown = false;
    this.newPassword = '';
    this.message = '';
  }

  /** Keep the selected-user reference pointing at fresh data after a reload. */
  private syncSelectedUser(): void {
    if (this.selectedUser) {
      this.selectedUser = this.users.find(u => u.id === this.selectedUser!.id) ?? null;
    }
  }

  @HostListener('document:click', ['$event'])
  onDocumentClick(event: MouseEvent): void {
    if (this.showDropdown && this.searchBox && !this.searchBox.nativeElement.contains(event.target as Node)) {
      this.showDropdown = false;
    }
  }

  @HostListener('document:keydown.escape')
  onEscape(): void {
    this.showDropdown = false;
  }

  // ── Admin role ──────────────────────────────────────────
  makeAdmin(): void {
    if (this.selectedUser && !this.selectedUser.admin) this.setAdminRole(true);
  }

  revokeAdmin(): void {
    if (this.selectedUser && this.selectedUser.admin) this.setAdminRole(false);
  }

  /** Revoke admin straight from the current-admins list (no search needed). */
  removeAdmin(user: IAdminUser): void {
    if (user.username === this.currentUsername) return;
    this.removingUsername = user.username;
    this.adminsError = '';
    this.adminService.setAdmin(user.username, false).subscribe({
      next: (ok) => {
        this.removingUsername = null;
        if (ok) this.loadUsers();
        else this.adminsError = this.translate.instant('ADMIN.ERROR');
      },
      error: () => {
        this.removingUsername = null;
        this.adminsError = this.translate.instant('ADMIN.ERROR');
      }
    });
  }

  private setAdminRole(admin: boolean): void {
    if (!this.selectedUser) return;
    this.savingAdmin = true;
    this.message = '';
    this.adminService.setAdmin(this.selectedUser.username, admin).subscribe({
      next: (ok) => {
        this.savingAdmin = false;
        if (ok) {
          this.showMessage(this.translate.instant(admin ? 'ADMIN.ADMIN_GRANTED' : 'ADMIN.ADMIN_REVOKED'), false);
          this.loadUsers();
        } else {
          this.showMessage(this.translate.instant('ADMIN.ERROR'), true);
        }
      },
      error: () => { this.savingAdmin = false; this.showMessage(this.translate.instant('ADMIN.ERROR'), true); }
    });
  }

  // ── Password ────────────────────────────────────────────
  changePassword(): void {
    if (!this.selectedUser) return;
    if (!this.newPassword || this.newPassword.length < 6) {
      this.showMessage(this.translate.instant('ADMIN.PASSWORD_MIN_LENGTH'), true);
      return;
    }
    this.savingPassword = true;
    this.message = '';
    this.adminService.changePassword(this.selectedUser.username, this.newPassword).subscribe({
      next: (ok) => {
        this.savingPassword = false;
        if (ok) {
          this.showMessage(this.translate.instant('ADMIN.PASSWORD_CHANGED'), false);
          this.newPassword = '';
        } else {
          this.showMessage(this.translate.instant('ADMIN.ERROR'), true);
        }
      },
      error: () => { this.savingPassword = false; this.showMessage(this.translate.instant('ADMIN.ERROR'), true); }
    });
  }

  private showMessage(msg: string, error: boolean): void {
    this.message = msg;
    this.messageError = error;
  }
}

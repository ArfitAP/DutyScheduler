import { Component, OnDestroy, OnInit } from '@angular/core';
import { Subscription } from 'rxjs';
import { TranslateService } from '@ngx-translate/core';
import { IRoom } from 'src/app/_models/Room';
import { RoomService } from 'src/app/_services/room.service';
import { TokenStorageService } from 'src/app/_services/token-storage.service';

@Component({
    selector: 'app-home',
    templateUrl: './home.component.html',
    styleUrls: ['./home.component.css'],
    standalone: false
})
export class HomeComponent implements OnInit, OnDestroy {

  isLoggedIn = false;
  isAdmin = false;
  rooms: IRoom[] = [];

  // Join by code
  joinCode = '';
  joinMessage = '';
  joinError = false;

  private roomsChangedSub?: Subscription;

  constructor(
    private tokenStorageService: TokenStorageService,
    private roomService: RoomService,
    private translate: TranslateService
  ) { }

  ngOnInit(): void {
    this.isLoggedIn = !!this.tokenStorageService.getToken();
    if (this.isLoggedIn) {
      const roles: string[] = this.tokenStorageService.getUser()?.roles ?? [];
      this.isAdmin = roles.includes('ROLE_ADMIN');
      this.loadRooms();

      // Refresh "my rooms" when membership changes (e.g. an invitation was
      // accepted from the navbar) without requiring a page reload.
      this.roomsChangedSub = this.roomService.roomsChanged$.subscribe(() => this.loadRooms());
    }
  }

  ngOnDestroy(): void {
    this.roomsChangedSub?.unsubscribe();
  }

  loadRooms(): void {
    this.roomService.getMyRooms().subscribe({
      next: (data) => { this.rooms = data; },
      error: () => { this.rooms = []; }
    });
  }

  requestToJoin(): void {
    if (!this.joinCode.trim()) return;
    this.joinMessage = '';
    this.joinError = false;

    this.roomService.requestToJoin(this.joinCode.trim()).subscribe({
      next: (data) => {
        this.joinMessage = data.message;
        this.joinError = false;
        this.joinCode = '';
      },
      error: (err) => {
        this.joinMessage = err.error ? JSON.parse(err.error).message : this.translate.instant('HOME.JOIN_ERROR');
        this.joinError = true;
      }
    });
  }
}
